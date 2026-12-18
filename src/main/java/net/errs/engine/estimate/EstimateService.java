package net.errs.engine.estimate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineDb.RowMapper;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;

/**
 * Estimates and work-order conversion (kb/08 §4.2).
 *
 * <p>Corrections vs legacy:
 * <ul>
 *   <li>conversion keeps an FK: work_orders.estimate_id points at the
 *       source estimate (legacy had NO link — tblWorkorders lacks any
 *       EstimateID column);</li>
 *   <li>conversion is idempotent-guarded by estimate status (draft/sent →
 *       approved on conversion; second conversion => Duplicate);</li>
 *   <li>no financial postings happen at estimate stage or conversion —
 *       GL/AR/inventory effects occur only when the resulting WO is
 *       completed/parts added (legacy parity: stock decrements at WO part
 *       entry, which conversion performs via WorkOrderService.addPart).</li>
 * </ul>
 */
public final class EstimateService {

    /** Estimate line input. */
    public record Line(String kind, Long partId, Long laborCodeId,
                       String description, BigDecimal quantity,
                       BigDecimal unitPrice, boolean taxable) {}

    private final EngineDb db;
    private final long shopId;
    private final net.errs.engine.workorder.WorkOrderService workOrders;

    /** QA F4: estimates.problem / estimate_lines.description are TEXT —
     *  65535 BYTES under utf8mb4, counted in bytes, never characters
     *  (house pattern: CustomerService.capText). */
    private static final int TEXT_MAX = 65535;

    public EstimateService(EngineDb db, long shopId,
                           net.errs.engine.workorder.WorkOrderService workOrders) {
        this.db = db;
        this.shopId = shopId;
        this.workOrders = workOrders;
    }

    public long createEstimate(String estimateNumber, long customerId,
                               Long assetId, String problem,
                               LocalDate validUntil) {
        if (estimateNumber == null || estimateNumber.isBlank()) {
            throw new ErrsException.Validation("estimate number required");
        }
        // QA F4: estimates.estimate_number is VARCHAR(50) and
        // estimates.problem is TEXT (65535 BYTES, utf8mb4) —
        // over-width input used to surface as a MySQL 1406 / H2
        // strict-length Invariant 500 instead of a labelled 400.
        cap(estimateNumber, 50, "estimate number");
        capText(problem, TEXT_MAX, "problem");
        return db.inTx(conn -> {
            Long dup = EngineDb.querySingle(conn,
                    "SELECT estimate_id FROM estimates"
                    + " WHERE shop_id = ? AND estimate_number = ?",
                    rs -> rs.getLong(1), shopId, estimateNumber);
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "estimate number already exists: " + estimateNumber);
            }
            // QA-5/F7: references validated at the edge — a
            // well-formed but nonexistent customer/asset used to
            // fall through to the FK violation and surface as an
            // Invariant 500. Existence only (soft-deleted rows keep
            // today's behavior; no other callers of createEstimate).
            requireRef(conn, "customers", "customer_id",
                    customerId, "customer");
            if (assetId != null) {
                requireRef(conn, "assets", "asset_id",
                        assetId, "asset");
            }
            try {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO estimates (estimate_number, shop_id,"
                        + " customer_id, asset_id, status, problem, valid_until)"
                        + " VALUES (?, ?, ?, ?, 'draft', ?, ?)",
                        estimateNumber, shopId, customerId, assetId, problem,
                        validUntil == null ? null
                                : java.sql.Date.valueOf(validUntil));
            } catch (java.sql.SQLException e) {
                if (e.getErrorCode() == 1062) {
                    // unique (shop_id, estimate_number): a concurrent
                    // duplicate submission won the race — the pre-check
                    // ran on an older REPEATABLE READ snapshot. Idempotent
                    // outcome (same pattern as the payment inserts).
                    throw new ErrsException.Duplicate(
                            "estimate number already exists: " + estimateNumber);
                }
                throw new ErrsException.Invariant(
                        "estimate insert failed", e);
            }
        });
    }

    /** QA-5/F7: edge-validate an FK reference before INSERT — a
     *  well-formed but nonexistent reference used to surface as an
     *  Invariant 500 from the raw constraint violation. Existence
     *  only; mirrors the per-service requireExists convention. */
    private static void requireRef(java.sql.Connection conn, String table,
            String pk, long id, String label) throws java.sql.SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM " + table + " WHERE " + pk + " = ?",
                rs -> rs.getLong(1), id);
        if (n == null || n == 0) {
            throw new ErrsException.Validation(label + " not found");
        }
    }

    /** QA F4: VARCHAR width cap — overlong input is a labelled 400 at
     *  the edge, never a MySQL 1406 / H2 strict-VARCHAR Invariant
     *  (house pattern: CustomerService.cap). */
    private static void cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
    }

    /** QA F4: TEXT columns count BYTES (utf8mb4: up to 3 per
     *  character), never characters (house pattern:
     *  CustomerService.capText). */
    private static void capText(String s, int maxBytes, String field) {
        if (s != null && s.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length
                > maxBytes) {
            throw new ErrsException.Validation(
                    field + " too long (max " + maxBytes + " bytes)");
        }
    }

    public long addLine(long estimateId, Line line) {
        if (!List.of("part", "labor", "sublet", "fee", "discount")
                .contains(line.kind())) {
            throw new ErrsException.Validation("bad estimate line kind");
        }
        // negative lines are returns/credits: unsupported legacy class
        // (compat-matrix 2.11) — refuse explicitly instead of inventing
        if (line.quantity() == null || line.quantity().signum() <= 0) {
            throw new ErrsException.Validation(
                    "estimate quantity must be greater than zero");
        }
        if (line.unitPrice() == null || line.unitPrice().signum() < 0) {
            throw new ErrsException.Validation(
                    "estimate unit price must be >= 0");
        }
        // QA F7 class: estimate_lines.description is NOT NULL — a
        // missing description is a caller error (400), never a raw
        // SQLException escaping as Invariant (500); the same shape
        // WorkOrderService.addLabor already enforces. An empty
        // string stays legal (the page form submits it).
        if (line.description() == null) {
            throw new ErrsException.Validation(
                    "estimate line description required");
        }
        // QA F4: schema widths — estimate_lines.description is TEXT
        // (65535 BYTES, utf8mb4), quantity DECIMAL(18,4), unit_price
        // DECIMAL(19,4). fitWidth rounds HALF_UP to the column scale
        // (matching MariaDB's insert-time rounding) and rejects
        // integer-part overflow; over-width input used to surface as a
        // 1406/1264 Invariant 500. The caps are service-side so they
        // hold on H2 MODE=MySQL exactly as on MariaDB.
        capText(line.description(), TEXT_MAX, "description");
        BigDecimal quantity = Money.fitWidth(line.quantity(), 18, 4,
                "quantity");
        BigDecimal unitPrice = Money.fitWidth(line.unitPrice(), 19, 4,
                "unitPrice");
        return db.inTx(conn -> {
            requireDraft(conn, estimateId);
            // QA-8 FK-existence sweep: line refs validated at the edge
            // — a well-formed but nonexistent part/labor code used to
            // fall through to the FK violation (fk_est_line_part /
            // fk_est_line_labor) and surface as an Invariant 500.
            // Existence only (QA-5/F7 convention).
            if (line.partId() != null) {
                requireRef(conn, "parts", "part_id",
                        line.partId(), "part");
            }
            if (line.laborCodeId() != null) {
                requireRef(conn, "labor_codes", "labor_code_id",
                        line.laborCodeId(), "labor code");
            }
            Integer max = EngineDb.querySingle(conn,
                    "SELECT line_number FROM estimate_lines"
                    + " WHERE estimate_id = ? ORDER BY line_number DESC LIMIT 1 FOR UPDATE",
                    rs -> rs.getInt(1), estimateId);
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO estimate_lines (estimate_id, line_number,"
                    + " line_kind, part_id, labor_code_id, description,"
                    + " quantity, unit_price, taxable)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    estimateId, (max == null ? 0 : max) + 1, line.kind(),
                    line.partId(), line.laborCodeId(), line.description(),
                    quantity, unitPrice, line.taxable);
            return id;
        });
    }

    /**
     * Convert an approved estimate into an open WO. Labor/sublet/fee/discount
     * lines copy across; part lines go through WorkOrderService.addPart so
     * stock items decrement at conversion (legacy WO-entry timing).
     *
     * @return new work_order_id
     */
    public long convertToWo(long estimateId, String woNumber,
                            Long employeeId, BigDecimal taxRate) {
        return db.inTx(conn -> {
            var est = EngineDb.queryRow(conn,
                    "SELECT estimate_id, customer_id, asset_id, status"
                    + " FROM estimates WHERE estimate_id = ? AND shop_id = ? FOR UPDATE",
                    estimateId, shopId);
            if (est == null) {
                throw new ErrsException.Validation(
                        "unknown estimate " + estimateId);
            }
            String status = (String) est.get("status");
            if (!List.of("draft", "sent").contains(status)) {
                throw new ErrsException.Duplicate(
                        "estimate not convertible (status " + status + ")");
            }
            long woId = workOrders.createWo(woNumber,
                    ((Number) est.get("customer_id")).longValue(),
                    (Long) est.get("asset_id"), employeeId, taxRate, false,
                    (String) null, null);
            // link FK (createWo cannot know estimate yet)
            EngineDb.exec(conn,
                    "UPDATE work_orders SET estimate_id = ? WHERE work_order_id = ?",
                    estimateId, woId);
            var lines = EngineDb.queryList(conn,
                    "SELECT line_kind, part_id, description, quantity,"
                    + " unit_price, taxable, estimate_line_id, labor_code_id FROM estimate_lines"
                    + " WHERE estimate_id = ? ORDER BY line_number",
                    (RowMapper<Object[]>) rs -> new Object[]{
                            rs.getString(1), rs.getObject(2), rs.getString(3),
                            rs.getBigDecimal(4), rs.getBigDecimal(5),
                            rs.getBoolean(6), rs.getLong(7), rs.getObject(8)},
                    estimateId);
            var pricing = new net.errs.engine.pricing.PricingService(db, shopId);
            for (Object[] l : lines) {
                String kind = (String) l[0];
                BigDecimal qty = (BigDecimal) l[3];
                BigDecimal price = (BigDecimal) l[4];
                boolean taxable = (Boolean) l[5];
                switch (kind) {
                    case "labor" -> {
                        long lineId = workOrders.addLabor(woId, (String) l[2], qty, price,
                                taxable, l[7] == null ? null : ((Number) l[7]).longValue(),
                                null, false);
                        var quote = pricing.decision("estimate", (Long) l[6]);
                        if (quote != null) pricing.snapshot("wo_labor", lineId, quote);
                    }
                    case "part" -> {
                        var quote = pricing.decision("estimate", (Long) l[6]);
                        long lineId = workOrders.addPart(woId,
                                l[1] == null ? null : ((Number) l[1]).longValue(),
                                quote == null ? null : quote.vendorId(), (String) l[2], qty,
                                price, quote == null ? null : quote.cost(), BigDecimal.ZERO,
                                BigDecimal.ZERO, BigDecimal.ZERO, taxable, false);
                        if (quote != null) pricing.snapshot("wo_part", lineId, quote);
                    }
                    case "sublet" -> workOrders.addSublet(woId, null,
                            (String) l[2], price, null, taxable);
                    case "fee", "discount" -> workOrders.addCharge(woId, kind,
                            (String) l[2], price, taxable);
                    default -> throw new ErrsException.Validation(
                            "unknown line kind " + kind);
                }
            }
            EngineDb.exec(conn,
                    "UPDATE estimates SET status = 'approved' WHERE estimate_id = ?",
                    estimateId);
            return woId;
        });
    }

    /** Delete only an unconverted, editable estimate; no ledger or inventory effects. */
    public void deleteOpen(long estimateId) {
        db.inTx(conn -> {
            requireDraft(conn,estimateId);
            Long linked = EngineDb.querySingle(conn,"SELECT COUNT(*) FROM work_orders WHERE estimate_id=?",
                    rs->rs.getLong(1),estimateId);
            if (linked != null && linked > 0) throw new ErrsException.State("Estimate has a linked work order");
            String number = EngineDb.querySingle(conn,"SELECT estimate_number FROM estimates WHERE estimate_id=? AND shop_id=?",
                    rs->rs.getString(1),estimateId,shopId);
            var pricing=new net.errs.engine.pricing.PricingService(db,shopId);
            if (pricing.installed()) EngineDb.exec(conn,
                    "DELETE FROM pricing_decisions"
                    + " WHERE shop_id=? AND line_kind='estimate'"
                    + " AND line_id IN (SELECT l.estimate_line_id"
                    + " FROM estimate_lines l WHERE l.estimate_id=?)",
                    shopId,estimateId);
            EngineDb.exec(conn,"DELETE FROM estimate_lines WHERE estimate_id=?",estimateId);
            EngineDb.exec(conn,"DELETE FROM estimates WHERE estimate_id=? AND shop_id=?",estimateId,shopId);
            EngineDb.exec(conn,"INSERT INTO audit_events (entity_type,entity_id,action,origin,after_data)"
                    + " VALUES ('estimate',?,'delete','errs',JSON_OBJECT('number',?))",estimateId,number);
            return null;
        });
    }

    private void requireDraft(java.sql.Connection conn, long estimateId) {
        try {
            var est = EngineDb.queryRow(conn,
                    "SELECT status FROM estimates WHERE estimate_id = ?"
                    + " AND shop_id = ? FOR UPDATE", estimateId, shopId);
            if (est == null) {
                throw new ErrsException.Validation(
                        "unknown estimate " + estimateId);
            }
            if (!List.of("draft", "sent").contains(est.get("status"))) {
                throw new ErrsException.State(
                        "estimate not editable (status " + est.get("status")
                        + ")");
            }
        } catch (ErrsException e) {
            throw e;
        } catch (Exception e) {
            throw new ErrsException.Invariant("estimate lookup failed", e);
        }
    }
}

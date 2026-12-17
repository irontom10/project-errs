package net.errs.engine.workorder;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineDb.RowMapper;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.gl.JournalPoster;
import net.errs.engine.gl.JournalPoster.Line;
import net.errs.engine.gl.JournalPoster.Request;
import net.errs.engine.inventory.InventoryService;

/**
 * Work-order lifecycle: create → lines → complete (close-out) → reopen →
 * reclose → delete (kb/08 §2). Every public operation is one atomic
 * transaction via {@link EngineDb#inTx}.
 *
 * <p>Corrected behaviors vs legacy (compat-matrix items):
 * <ul>
 *   <li>complete() posts ONE balanced journal entry in the NEW direction
 *       convention (Dr AR/Checking total; Cr revenue components; Dr COGS +
 *       Dr discounts; Cr sales tax only when tax &gt; 0) — no additive
 *       duplicate batches;</li>
 *   <li>reclose() REVERSES the prior close entry and re-posts new totals
 *       (legacy appended without reversal, kb/08 §2.5b);</li>
 *   <li>reopen() of an invoiced WO voids the invoice and reverses the GL
 *       (legacy left AR/GL untouched — anomaly class);</li>
 *   <li>delete of an open WO is a soft delete with compensating inventory
 *       reversals (legacy hard-deleted without restoring stock);</li>
 *   <li>close idempotency: (source_kind, source_reference) unique —
 *       replay raises Duplicate.</li>
 * </ul>
 */
public final class WorkOrderService {

    /** Immutable result of a successful complete(). */
    public record Completion(long workOrderId, String workOrderNumber,
                             long invoiceId, long journalEntryId,
                             WoCalculator.Totals totals) {}

    private final EngineDb db;
    private final long shopId;
    private volatile AccountMap accounts;
    private final JournalPoster poster;
    private final InventoryService inventory;
    private final WoCalculator.TaxPolicy taxPolicy;

    public WorkOrderService(EngineDb db, long shopId, AccountMap accounts,
                            JournalPoster poster, InventoryService inventory,
                            WoCalculator.TaxPolicy taxPolicy) {
        this.db = db;
        this.shopId = shopId;
        this.accounts = accounts;
        this.poster = poster;
        this.inventory = inventory;
        this.taxPolicy = taxPolicy;
    }

    /** Late-set by ErrsEngine facade after lazy account-map load. */
    public void setAccounts(AccountMap accounts) {
        this.accounts = accounts;
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    public long createWo(String woNumber, long customerId, Long assetId,
                         Long employeeId, BigDecimal taxRate,
                         boolean taxExempt, String complaint,
                         LocalDateTime receivedAt) {
        return createWo(woNumber, customerId, assetId, employeeId,
                taxRate, taxExempt, complaint, receivedAt, null);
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

    /** With odometer capture (legacy Select Vehicle dialog Odometer
     *  field, vm/shots/odo.png / mileprompt.png): odometer_in. */
    public long createWo(String woNumber, long customerId, Long assetId,
                         Long employeeId, BigDecimal taxRate,
                         boolean taxExempt, String complaint,
                         LocalDateTime receivedAt, Long odometerIn) {
        if (woNumber == null || woNumber.isBlank()) {
            throw new ErrsException.Validation("work order number required");
        }
        if (taxRate != null && taxRate.signum() < 0) {
            throw new ErrsException.Validation("tax rate must be >= 0");
        }
        return db.inTx(conn -> {
            Long dup = EngineDb.querySingle(conn,
                    "SELECT work_order_id FROM work_orders"
                    + " WHERE shop_id = ? AND work_order_number = ?",
                    rs -> rs.getLong(1), shopId, woNumber);
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "work order number already exists: " + woNumber);
            }
            // QA-5/F7: references validated at the edge — a
            // well-formed but nonexistent customer/asset/employee
            // used to fall through to the FK violation and surface
            // as an Invariant 500. Existence only: soft-deleted
            // rows keep today's behavior (no other callers of
            // createWo besides the page/API controllers).
            requireRef(conn, "customers", "customer_id",
                    customerId, "customer");
            if (assetId != null) {
                requireRef(conn, "assets", "asset_id",
                        assetId, "asset");
            }
            if (employeeId != null) {
                requireRef(conn, "employees", "employee_id",
                        employeeId, "employee");
            }
            long id;
            try {
                id = EngineDb.insertReturnKey(conn,
                        "INSERT INTO work_orders (work_order_number, shop_id,"
                        + " customer_id, asset_id, assigned_employee_id, status,"
                        + " sales_tax_rate, tax_exempt, complaint, received_at,"
                        + " odometer_in) VALUES (?, ?, ?, ?, ?, 'open', ?, ?, ?,"
                        + " ?, ?)",
                        woNumber, shopId, customerId, assetId, employeeId,
                        taxRate == null ? BigDecimal.ZERO : taxRate,
                        taxExempt, complaint,
                        receivedAt == null ? null : java.sql.Timestamp.valueOf(receivedAt),
                        odometerIn);
            } catch (SQLException e) {
                if (e.getErrorCode() == 1062) {
                    // unique (shop_id, work_order_number): a concurrent
                    // duplicate submission won the race — the pre-check
                    // ran on an older REPEATABLE READ snapshot. Idempotent
                    // outcome (same pattern as the payment inserts).
                    throw new ErrsException.Duplicate(
                            "work order number already exists: " + woNumber);
                }
                throw new ErrsException.Invariant(
                        "work order insert failed", e);
            }
            EngineDb.exec(conn,
                    "INSERT INTO audit_events (entity_type, entity_id, action,"
                    + " origin, after_data) VALUES ('work_order', ?, 'insert',"
                    + " 'errs', JSON_OBJECT('wo', ?))", id, woNumber);
            return id;
        });
    }

    // ------------------------------------------------------------------
    // lines
    // ------------------------------------------------------------------

    /** Adds a labor line; legacy timing: rates stored per line (kb/08 §2.2). */
    public long addLabor(long woId, String description, BigDecimal hours,
                         BigDecimal rate, boolean taxable, Long laborCodeId,
                         Long employeeId, boolean warranty) {
        if (description == null) {
            // work_order_labor.description is NOT NULL: a missing
            // description is a caller error (400), never a raw
            // SQLException escaping as Invariant (500).
            throw new ErrsException.Validation(
                    "labor description required");
        }
        if (hours == null || hours.signum() < 0) {
            throw new ErrsException.Validation(
                    "labor hours must be >= 0");
        }
        // hours == 0 is legal legacy data (work performed, nothing billed:
        // LaborTotal = 0, verified WO 4562 line 1636 posted consistently).
        // Such lines contribute nothing and are skipped on invoice copy
        // (invoice_lines requires quantity <> 0).
        return db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            // QA-8 FK-existence sweep: labor_code/employee refs
            // validated at the edge — a well-formed but nonexistent
            // ref used to fall through to the FK violation and
            // surface as an Invariant 500 ("database failure").
            // Existence only (QA-5/F7 convention).
            if (laborCodeId != null) {
                requireRef(conn, "labor_codes", "labor_code_id",
                        laborCodeId, "labor code");
            }
            if (employeeId != null) {
                requireRef(conn, "employees", "employee_id",
                        employeeId, "employee");
            }
            int lineNo = nextLineNo(conn, "work_order_labor",
                    "work_order_id", woId, "line_number");
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO work_order_labor (work_order_id, labor_code_id,"
                    + " employee_id, line_number, description, estimated_hours,"
                    + " hourly_rate, taxable, warranty)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    woId, laborCodeId, employeeId, lineNo, description, hours,
                    rate, taxable, warranty);
            touch(conn, woId);
            return id;
        });
    }

    /**
     * Adds a part line. Stock items decrement inventory AT ENTRY (verified
     * legacy timing, kb/08 §2.1); non-stock parts (stock_item=false) never
     * move inventory. Unit cost is captured for COGS at close.
     */
    public long addPart(long woId, Long partId, Long vendorId,
                        String description, BigDecimal quantity,
                        BigDecimal unitPrice, BigDecimal unitCost,
                        BigDecimal coreCharge, BigDecimal hazardousCharge,
                        BigDecimal fet, boolean taxable, boolean warranty) {
        if (description == null) {
            // work_order_parts.description is NOT NULL: reject at entry
            // instead of letting the constraint surface as a 500.
            throw new ErrsException.Validation(
                    "part description required");
        }
        if (quantity == null || quantity.signum() == 0) {
            throw new ErrsException.Validation("part quantity required, nonzero");
        }
        return db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            int lineNo = nextLineNo(conn, "work_order_parts",
                    "work_order_id", woId, "line_number");
            boolean stockItem = true;
            if (partId != null) {
                Boolean si = EngineDb.querySingle(conn,
                        "SELECT stock_item FROM parts WHERE part_id = ?",
                        rs -> rs.getBoolean(1), partId);
                if (si == null) {
                    throw new ErrsException.Validation(
                            "unknown part_id: " + partId);
                }
                stockItem = si;
            }
            // QA-8 FK-existence sweep: the vendor ref was the one
            // unvalidated FK on this INSERT (part_id was already
            // edge-validated above). Existence only.
            if (vendorId != null) {
                requireRef(conn, "vendors", "vendor_id",
                        vendorId, "vendor");
            }
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " vendor_id, line_number, description, quantity,"
                    + " unit_price, unit_cost, core_charge, hazardous_charge,"
                    + " federal_excise_tax, taxable, warranty)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    woId, partId, vendorId, lineNo, description, quantity,
                    unitPrice, unitCost, Money.nz(coreCharge),
                    Money.nz(hazardousCharge), Money.nz(fet), taxable, warranty);
            if (partId != null && stockItem) {
                inventory.consumeForWoPart(conn, partId, quantity, id, unitCost);
            }
            touch(conn, woId);
            return id;
        });
    }

    public long addSublet(long woId, Long vendorId, String description,
                          BigDecimal salePrice, BigDecimal cost,
                          boolean taxable) {
        if (description == null) {
            // work_order_sublets.description is NOT NULL: reject at
            // entry instead of letting the constraint surface as 500.
            throw new ErrsException.Validation(
                    "sublet description required");
        }
        return db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            // QA-8 FK-existence sweep: vendor ref validated at the
            // edge (existence only — QA-5/F7 convention).
            if (vendorId != null) {
                requireRef(conn, "vendors", "vendor_id",
                        vendorId, "vendor");
            }
            int lineNo = nextLineNo(conn, "work_order_sublets",
                    "work_order_id", woId, "line_number");
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO work_order_sublets (work_order_id, vendor_id,"
                    + " line_number, description, cost, sale_price, taxable)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    woId, vendorId, lineNo, description, cost, salePrice, taxable);
            touch(conn, woId);
            return id;
        });
    }

    /** Fee (shop supplies) or discount line (migration 0002 table). */
    public long addCharge(long woId, String kind, String description,
                          BigDecimal amount, boolean taxable) {
        if (!"fee".equals(kind) && !"discount".equals(kind)) {
            throw new ErrsException.Validation(
                    "charge kind must be fee or discount");
        }
        if (description == null) {
            // work_order_charges.description is NOT NULL: reject at
            // entry instead of letting the constraint surface as 500.
            throw new ErrsException.Validation(
                    "charge description required");
        }
        if (amount == null) {
            // Null would otherwise reach the NOT NULL amount column and
            // surface as a raw SQLException (500) — reject at entry.
            throw new ErrsException.Validation("charge amount required");
        }
        return db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            int lineNo = nextLineNo(conn, "work_order_charges",
                    "work_order_id", woId, "line_number");
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO work_order_charges (work_order_id, line_number,"
                    + " charge_kind, description, amount, taxable)"
                    + " VALUES (?, ?, ?, ?, ?, ?)",
                    woId, lineNo, kind, description, amount, taxable);
            touch(conn, woId);
            return id;
        });
    }

    // ------------------------------------------------------------------
    // complete (close-out)
    // ------------------------------------------------------------------

    /**
     * Close-out: invoice snapshot + balanced GL post + AR/AR-gating per
     * terms. @param postToAr true when terms route to AR (legacy
     * UseWithAR=1 gate, kb/08 §2.3 step 3-5); false posts Dr CHECKING.
     */
    public Completion complete(long woId, boolean postToAr,
                               String paymentMethod, String termsCode) {
        return completeInternal(woId, postToAr, paymentMethod, termsCode, 1);
    }

    /**
     * Reclose after reopen: reverses nothing here — caller must reopen()
     * first (which reverses). closeSeq selects the idempotency reference
     * for Nth close of this WO.
     */
    public Completion reclose(long woId, boolean postToAr, String paymentMethod,
                              String termsCode, int closeSeq) {
        if (closeSeq < 2) {
            throw new ErrsException.Validation("closeSeq must be >= 2");
        }
        return completeInternal(woId, postToAr, paymentMethod, termsCode,
                closeSeq);
    }

    private Completion completeInternal(long woId, boolean postToAr,
                                        String paymentMethod, String termsCode,
                                        int closeSeq) {
        return db.inTx(conn -> {
            var wo = lockWo(conn, woId);
            String status = (String) wo.get("status");
            if (!List.of("open", "in_progress", "waiting").contains(status)) {
                if (List.of("completed", "invoiced").contains(status)) {
                    throw new ErrsException.Duplicate(
                            "WO already completed/invoiced (status " + status
                            + "); reopen before reclosing");
                }
                throw new ErrsException.State(
                        "WO not completable in status " + status);
            }
            WoCalculator.Totals totals = computeTotals(conn, woId);
            String woNumber = (String) wo.get("work_order_number");

            // invoice snapshot (invoice_number unique per close sequence)
            long invoiceId = insertInvoice(conn, wo, totals, termsCode,
                    closeSeq);

            // GL post (corrected shape, new convention)
            String sourceRef = closeSeq == 1 ? woNumber
                    : woNumber + ":close" + closeSeq;
            long entryId = poster.post(conn, buildCloseRequest(
                    wo, totals, postToAr, sourceRef));

            EngineDb.exec(conn,
                    "UPDATE work_orders SET status = 'invoiced',"
                    + " completed_at = CURRENT_TIMESTAMP(6) WHERE work_order_id = ?",
                    woId);
            EngineDb.exec(conn,
                    "INSERT INTO audit_events (entity_type, entity_id, action,"
                    + " origin, after_data) VALUES ('work_order', ?, 'post',"
                    + " 'errs', JSON_OBJECT('invoice', ?, 'entry', ?, 'total',"
                    + " CAST(? AS CHAR)))",
                    woId, invoiceId, entryId, totals.grandTotal().toPlainString());
            return new Completion(woId, woNumber, invoiceId, entryId, totals);
        });
    }

    /** Imported header totals remain historical. They cannot fund a new posting. */
    public WoCalculator.Totals displayTotals(Connection conn, long woId) throws SQLException {
        if ("H2".equals(conn.getMetaData().getDatabaseProductName())) {
            var historical = EngineDb.querySingle(conn,
                    "SELECT t.* FROM mdb_work_totals t"
                    + " JOIN work_orders w ON w.work_order_id = t.work_order_id"
                    + " WHERE w.work_order_id = ? AND w.shop_id = ?", rs ->
                    new WoCalculator.Totals(rs.getBigDecimal("labor"), rs.getBigDecimal("parts"),
                            null, rs.getBigDecimal("sublet"), rs.getBigDecimal("shop_fee"),
                            rs.getBigDecimal("discount"), rs.getBigDecimal("subtotal"), null,
                            Money.sum(rs.getBigDecimal("tax"),rs.getBigDecimal("tax2")),
                            rs.getBigDecimal("total")), woId, shopId);
            if (historical != null) return historical;
        }
        return computeTotals(conn, woId, true);
    }

    public WoCalculator.Totals computeTotals(Connection conn, long woId)
            throws SQLException {
        return computeTotals(conn, woId, false);
    }

    /** @param tolerant display-path totals: legacy rows the strict
     *  calculator refuses (negative quantity/price, negative tax rate)
     *  sum as stored instead of 400ing the page. Write paths keep
     *  tolerant=false. */
    public WoCalculator.Totals computeTotals(Connection conn, long woId,
                                             boolean tolerant)
            throws SQLException {
        List<WoCalculator.Line> lines = new ArrayList<>();
        BigDecimal effectiveRate = EngineDb.querySingle(conn,
                "SELECT sales_tax_rate, tax_exempt FROM work_orders"
                + " WHERE work_order_id = ? AND shop_id = ?",
                rs -> rs.getBoolean("tax_exempt") ? BigDecimal.ZERO
                        : Money.nz(rs.getBigDecimal("sales_tax_rate")), woId, shopId);
        if (effectiveRate == null) {
            throw new ErrsException.Validation("unknown work order: " + woId);
        }
        for (var r : EngineDb.queryList(conn,
                "SELECT estimated_hours, hourly_rate, taxable"
                + " FROM work_order_labor WHERE work_order_id = ?",
                (RowMapper<WoCalculator.Line>) rs -> new WoCalculator.LaborLine(
                        rs.getBigDecimal("estimated_hours"),
                        rs.getBigDecimal("hourly_rate"),
                        rs.getBoolean("taxable")), woId)) {
            lines.add(r);
        }
        for (var r : EngineDb.queryList(conn,
                "SELECT p.quantity, p.unit_price, p.unit_cost, p.core_charge,"
                + " p.hazardous_charge, p.federal_excise_tax, p.taxable"
                + " FROM work_order_parts p LEFT JOIN parts pt"
                + " ON pt.part_id = p.part_id"
                + " WHERE p.work_order_id = ?",
                (RowMapper<WoCalculator.Line>) rs -> new WoCalculator.PartLine(
                        rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("unit_price"),
                        rs.getBigDecimal("unit_cost"),
                        rs.getBigDecimal("core_charge"),
                        rs.getBigDecimal("hazardous_charge"),
                        rs.getBigDecimal("federal_excise_tax"),
                        rs.getBoolean("taxable")), woId)) {
            lines.add(r);
        }
        for (var r : EngineDb.queryList(conn,
                "SELECT sale_price, taxable FROM work_order_sublets"
                + " WHERE work_order_id = ?",
                (RowMapper<WoCalculator.Line>) rs -> new WoCalculator.SubletLine(
                        rs.getBigDecimal("sale_price"),
                        rs.getBoolean("taxable")), woId)) {
            lines.add(r);
        }
        for (var r : EngineDb.queryList(conn,
                "SELECT charge_kind, amount, taxable FROM work_order_charges"
                + " WHERE work_order_id = ?",
                (RowMapper<WoCalculator.Line>) rs -> {
                    BigDecimal amt = Money.round2(rs.getBigDecimal("amount"));
                    return "discount".equals(rs.getString("charge_kind"))
                            ? new WoCalculator.DiscountLine(amt)
                            : new WoCalculator.FeeLine(amt,
                                    rs.getBoolean("taxable"));
                }, woId)) {
            lines.add(r);
        }
        return tolerant
                ? WoCalculator.computeTolerant(lines, effectiveRate, taxPolicy)
                : WoCalculator.compute(lines, effectiveRate, taxPolicy);
    }

    private Request buildCloseRequest(java.util.Map<String, Object> wo,
                                      WoCalculator.Totals t, boolean postToAr,
                                      String sourceRef) {
        String woNumber = (String) wo.get("work_order_number");
        List<Line> lines = new ArrayList<>();
        // debit side: total receivable/cash + COGS + discount contra-revenue
        long drAccount = postToAr ? accounts.accountFor(AccountMap.ACCOUNTS_RECEIVABLE)
                : accounts.accountFor(AccountMap.CHECKING);
        lines.add(Line.dr(drAccount, t.grandTotal(),
                "WO " + woNumber + " close-out"));
        if (t.partsCostTotal().signum() > 0) {
            lines.add(Line.dr(accounts.accountFor(AccountMap.PARTS_COG),
                    t.partsCostTotal(), "COGS WO " + woNumber));
        }
        if (t.discountTotal().signum() > 0) {
            lines.add(Line.dr(accounts.accountFor(AccountMap.DISCOUNTS),
                    t.discountTotal(), "Discounts WO " + woNumber));
        }
        // credit side: revenue components + tax liability
        if (t.laborTotal().signum() > 0) {
            lines.add(Line.cr(accounts.accountFor(AccountMap.LABOR_REVENUE),
                    t.laborTotal(), "Labor WO " + woNumber));
        }
        if (t.partsTotal().signum() > 0) {
            lines.add(Line.cr(accounts.accountFor(AccountMap.PARTS_REVENUE),
                    t.partsTotal(), "Parts WO " + woNumber));
        }
        if (t.subletTotal().signum() > 0) {
            lines.add(Line.cr(accounts.accountFor(AccountMap.SUBLET_REVENUE),
                    t.subletTotal(), "Sublet WO " + woNumber));
        }
        if (t.feesTotal().signum() > 0) {
            lines.add(Line.cr(accounts.accountFor(AccountMap.SHOP_SUPPLIES),
                    t.feesTotal(), "Shop supplies WO " + woNumber));
        }
        if (t.taxAmount().signum() > 0) {
            lines.add(Line.cr(accounts.accountFor(AccountMap.SALES_TAX),
                    t.taxAmount(), "Sales tax WO " + woNumber));
        }
        if (t.partsCostTotal().signum() > 0) {
            lines.add(Line.cr(accounts.accountFor(AccountMap.INVENTORY_ASSET),
                    t.partsCostTotal(), "Inventory out WO " + woNumber));
        }
        return new Request(LocalDate.now(), "workorder_close", sourceRef,
                "Work order " + woNumber + " close-out", lines);
    }

    private long insertInvoice(Connection conn, java.util.Map<String, Object> wo,
                               WoCalculator.Totals t, String termsCode,
                               int closeSeq) throws SQLException {
        long custId = ((Number) wo.get("customer_id")).longValue();
        String woNumber = (String) wo.get("work_order_number");
        String invoiceNumber = closeSeq == 1 ? woNumber
                : woNumber + "-C" + closeSeq;
        long invoiceId = EngineDb.insertReturnKey(conn,
                "INSERT INTO invoices (shop_id, customer_id, work_order_id,"
                + " invoice_number, status, issued_on, payment_terms,"
                + " currency_code, subtotal, tax_amount, total_amount,"
                + " posted_at) VALUES (?, ?, ?, ?, 'issued', CURDATE(), ?,"
                + " 'USD', ?, ?, ?, CURRENT_TIMESTAMP(6))",
                shopId, custId, ((Number) wo.get("work_order_id")).longValue(),
                invoiceNumber, termsCode,
                t.grossTotal().subtract(t.discountTotal()), t.taxAmount(),
                t.grandTotal());
        int lineNo = 0;
        lineNo = copyInvoiceLines(conn, invoiceId,
                "SELECT l.work_order_labor_id, NULL, NULL, 'labor', l.description,"
                + " l.estimated_hours, l.hourly_rate,"
                // Full-precision product: estimated_hours is DECIMAL(12,8).
                // A CAST here would re-round hours before multiplication and
                // diverge from WoCalculator's line math (round the product
                // once, HALF_UP) whenever hours carry >4 decimals.
                + " l.estimated_hours * l.hourly_rate,"
                + " l.taxable FROM work_order_labor l"
                + " WHERE l.work_order_id = ? AND l.estimated_hours <> 0",
                woIdOf(wo), lineNo);
        lineNo = copyInvoiceLines(conn, invoiceId,
                "SELECT NULL, p.work_order_part_id, NULL, 'part', p.description,"
                + " p.quantity, p.unit_price,"
                + " ROUND(p.quantity * p.unit_price, 2) + p.core_charge"
                + " + p.hazardous_charge + p.federal_excise_tax,"
                + " p.taxable FROM work_order_parts p WHERE p.work_order_id = ?",
                woIdOf(wo), lineNo);
        lineNo = copyInvoiceLines(conn, invoiceId,
                "SELECT NULL, NULL, s.sublet_id, 'sublet', s.description,"
                + " 1, s.sale_price, s.sale_price, s.taxable"
                + " FROM work_order_sublets s WHERE s.work_order_id = ?",
                woIdOf(wo), lineNo);
        lineNo = copyInvoiceLines(conn, invoiceId,
                "SELECT NULL, NULL, NULL, CASE WHEN charge_kind = 'discount'"
                + " THEN 'discount' ELSE 'fee' END, description, 1, amount,"
                + " amount, taxable FROM work_order_charges"
                + " WHERE work_order_id = ?", woIdOf(wo), lineNo);
        if (t.taxAmount().signum() > 0) {
            EngineDb.exec(conn,
                    "INSERT INTO invoice_lines (invoice_id, line_number,"
                    + " line_kind, description, quantity, unit_price,"
                    + " line_subtotal, tax_amount, line_total)"
                    + " VALUES (?, ?, 'tax', 'Sales tax', 1, ?, ?, ?, ?)",
                    invoiceId, lineNo + 1, t.taxAmount(), t.taxAmount(),
                    t.taxAmount(), t.taxAmount());
        }
        return invoiceId;
    }

    private long woIdOf(java.util.Map<String, Object> wo) {
        return ((Number) wo.get("work_order_id")).longValue();
    }

    /**
     * Generic invoice-line copier: the SELECT must yield columns
     * (source_labor_id, source_part_id, source_sublet_id, kind, desc,
     *  qty, unit_price, line_subtotal, taxable). line_subtotal stored as
     * the rounded extend; discount lines get negative line_total.
     */
    private int copyInvoiceLines(Connection conn, long invoiceId,
                                 String selectSql, long woId,
                                 int startLineNo) throws SQLException {
        var rows = EngineDb.queryList(conn, selectSql,
                (RowMapper<Object[]>) rs -> new Object[]{
                        rs.getObject(1), rs.getObject(2), rs.getObject(3),
                        rs.getString(4), rs.getString(5), rs.getBigDecimal(6),
                        rs.getBigDecimal(7), rs.getBigDecimal(8),
                        rs.getBoolean(9)},
                woId);
        int lineNo = startLineNo;
        for (Object[] r : rows) {
            lineNo++;
            boolean isDiscount = "discount".equals(r[3]);
            BigDecimal sub = Money.round2(Money.nz((BigDecimal) r[7]));
            BigDecimal total = isDiscount ? sub.negate() : sub;
            EngineDb.exec(conn,
                    "INSERT INTO invoice_lines (invoice_id, line_number,"
                    + " line_kind, description, quantity, unit_price,"
                    + " line_subtotal, tax_amount, line_total,"
                    + " source_work_order_labor_id, source_work_order_part_id,"
                    + " source_work_order_sublet_id)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?)",
                    invoiceId, lineNo, r[3], r[4], r[5], r[6], sub, total,
                    r[0], r[1], r[2]);
        }
        return lineNo;
    }

    // ------------------------------------------------------------------
    // reopen / reclose / delete
    // ------------------------------------------------------------------

    /**
     * Reopen an invoiced WO: void the invoice, REVERSE the close journal
     * entry (corrected vs legacy, which left AR/GL untouched). WO returns
     * to 'open'; inventory is NOT restored (goods already issued — legacy
     * parity; restoration is a separate adjustment if physically returned).
     */
    /**
     * Assign (or unassign with null) the WO technician — legacy
     * frmSelectEmployee picker usage on the WO form/detail. Employee
     * must exist in the shop's employee list when assigning.
     */
    public void assignTechnician(long woId, Long employeeId) {
        db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            if (employeeId != null) {
                Long n = EngineDb.querySingle(conn,
                        "SELECT COUNT(*) FROM employees"
                        + " WHERE employee_id = ?",
                        rs -> rs.getLong(1), employeeId);
                if (n == null || n == 0) {
                    throw new ErrsException.Validation(
                            "unknown employee: " + employeeId);
                }
            }
            EngineDb.exec(conn,
                    "UPDATE work_orders SET assigned_employee_id = ?"
                    + " WHERE work_order_id = ? AND shop_id = ?",
                    employeeId, woId, shopId);
            return null;
        });
    }

    /**
     * Update the WO recommendations text (legacy frmWODetail
     * Recommendation field / tblWorkorders.Recomandation — the
     * standard-recommendations library tblStandardRecommendations
     * is 0 rows in the shop snapshot, so this field is the surface
     * that carries recommendation text; report templates render it
     * as the "Recommendations:" cell).
     */
    public void updateRecommendations(long woId, String text) {
        db.inTx(conn -> {
            lockWo(conn, woId, true);
            EngineDb.exec(conn,
                    "UPDATE work_orders SET recommendations = ?"
                    + " WHERE work_order_id = ? AND shop_id = ?",
                    text == null || text.isBlank() ? null : text.trim(),
                    woId, shopId);
            return null;
        });
    }

    /** Legacy frmWorkordersEdit (Edit Current Workorder,
     *  vm/shots/tax1.png): the schema-backed field subset of the
     *  dialog — sales tax rate, tax exempt, received/required/
     *  finished dates, mileage in/out, PO reference. Legacy fields
     *  without an ERRS column (alt customer, service writer, second
     *  tax rates, labor discount, warranty, do-not-print) render
     *  disabled with a kb/13 delta tooltip. */
    public void updateWoEdit(long woId, Map<String, String> form) {
        // Parse everything before opening the transaction: bad form
        // input is a Validation (400), never a NumberFormatException /
        // IllegalArgumentException escaping as a 500.
        //
        // Field semantics: a key ABSENT from the form keeps its stored
        // value (a partial submit must not silently NULL dates it never
        // carried — bug-hunt fixture loss); a key present but blank
        // clears the column, matching the edit dialog's empty inputs.
        BigDecimal rate = null;
        boolean rateSet = false;
        String v = form.get("salesTaxRate");
        if (v != null) {
            rateSet = true;
            if (v.isBlank()) {
                rate = BigDecimal.ZERO;
            } else {
                try {
                    rate = new BigDecimal(v.trim());
                } catch (NumberFormatException e) {
                    throw new ErrsException.Validation(
                            "sales tax rate must be a number: " + v);
                }
            }
            if (rate.signum() < 0) {
                throw new ErrsException.Validation(
                        "sales tax rate must be >= 0");
            }
            if (rate.scale() > 6) {
                // sales_tax_rate is DECIMAL(9,6): reject instead of
                // letting the driver silently round.
                throw new ErrsException.Validation(
                        "sales tax rate supports at most 6 decimal places");
            }
        }
        Boolean taxExempt = form.containsKey("taxExempt")
                ? Boolean.parseBoolean(form.get("taxExempt")) : null;
        Long odometerIn = form.containsKey("odometerIn")
                ? blankLong(form.get("odometerIn"), "odometer in") : null;
        Long odometerOut = form.containsKey("odometerOut")
                ? blankLong(form.get("odometerOut"), "odometer out") : null;
        java.sql.Date receivedAt = form.containsKey("receivedAt")
                ? blankDate(form.get("receivedAt"), "received date") : null;
        java.sql.Date requiredAt = form.containsKey("requiredAt")
                ? blankDate(form.get("requiredAt"), "required date") : null;
        java.sql.Date completedAt = form.containsKey("completedAt")
                ? blankDate(form.get("completedAt"), "completed date") : null;
        String po = form.containsKey("poNumber")
                ? (form.get("poNumber") == null
                        || form.get("poNumber").isBlank()
                    ? null : form.get("poNumber").trim())
                : null;
        boolean poSet = form.containsKey("poNumber");
        var sets = new java.util.ArrayList<String>();
        var args = new java.util.ArrayList<Object>();
        if (rateSet) { sets.add("sales_tax_rate = ?"); args.add(rate); }
        if (taxExempt != null) { sets.add("tax_exempt = ?"); args.add(taxExempt); }
        if (form.containsKey("odometerIn")) {
            sets.add("odometer_in = ?"); args.add(odometerIn);
        }
        if (form.containsKey("odometerOut")) {
            sets.add("odometer_out = ?"); args.add(odometerOut);
        }
        if (form.containsKey("receivedAt")) {
            sets.add("received_at = ?"); args.add(receivedAt);
        }
        if (form.containsKey("requiredAt")) {
            sets.add("required_at = ?"); args.add(requiredAt);
        }
        if (form.containsKey("completedAt")) {
            sets.add("completed_at = ?"); args.add(completedAt);
        }
        if (poSet) {
            sets.add("purchase_order_reference = ?"); args.add(po);
        }
        if (sets.isEmpty()) {
            return; // nothing submitted: no-op, not a full wipe
        }
        String sql = "UPDATE work_orders SET "
                + String.join(", ", sets)
                + " WHERE work_order_id = ? AND shop_id = ?";
        var all = new java.util.ArrayList<Object>(args);
        all.add(woId);
        all.add(shopId);
        db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            EngineDb.exec(conn, sql, all.toArray());
            return null;
        });
    }

    private static Long blankLong(String s, String label) {
        if (s == null || s.isBlank()) return null;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    label + " must be a number: " + s);
        }
    }

    private static java.sql.Date blankDate(String s, String label) {
        if (s == null || s.isBlank()) return null;
        try {
            return java.sql.Date.valueOf(s.trim());
        } catch (IllegalArgumentException e) {
            throw new ErrsException.Validation(
                    label + " must be a date (yyyy-MM-dd): " + s);
        }
    }

    /** Legacy frmWOProblem: complaint (Vehicle Problems) edit —
     *  tblWorkorders.Complaint. */
    public void updateComplaint(long woId, String text) {
        db.inTx(conn -> {
            lockWo(conn, woId, true);
            EngineDb.exec(conn,
                    "UPDATE work_orders SET complaint = ?"
                    + " WHERE work_order_id = ? AND shop_id = ?",
                    text == null || text.isBlank() ? null : text.trim(),
                    woId, shopId);
            return null;
        });
    }

    /** Legacy frmWOChangeVehicle: re-point the WO at another asset
     *  owned by the same customer (asset_id). */
    public void changeVehicle(long woId, Long assetId) {
        db.inTx(conn -> {
            requireEditable(lockWo(conn, woId));
            if (assetId != null) {
                Integer owned = EngineDb.querySingle(conn,
                        "SELECT COUNT(*) FROM asset_customer_links l"
                        + " JOIN work_orders w"
                        + " ON w.customer_id = l.customer_id"
                        + " WHERE l.asset_id = ? AND w.work_order_id = ?",
                        rs -> rs.getInt(1), assetId, woId);
                if (owned == null || owned == 0) {
                    throw new ErrsException.Validation(
                            "vehicle not owned by the WO customer");
                }
            }
            EngineDb.exec(conn,
                    "UPDATE work_orders SET asset_id = ?"
                    + " WHERE work_order_id = ? AND shop_id = ?",
                    assetId, woId, shopId);
            return null;
        });
    }

    public void reopen(long woId, String reason) {
        db.inTx(conn -> {
            var wo = lockWo(conn, woId);
            String status = (String) wo.get("status");
            if (!List.of("completed", "invoiced").contains(status)) {
                throw new ErrsException.State(
                        "WO not in a completed state (status " + status + ")");
            }
            String woNumber = (String) wo.get("work_order_number");
            Long invoiceId = EngineDb.querySingle(conn,
                    "SELECT invoice_id FROM invoices WHERE work_order_id = ?"
                    + " AND status = 'issued'",
                    rs -> rs.getLong(1), woId);
            if (invoiceId != null) {
                EngineDb.exec(conn,
                        "UPDATE invoices SET status = 'void' WHERE invoice_id = ?",
                        invoiceId);
            }
            // Reverse every posted, not-yet-reversed close entry for this
            // WO: close-1 uses the bare WO number, close-2..N use
            // "<woNumber>:closeN". Two corrections (bug-hunt-r2):
            // - WO numbers are free-form text and may contain SQL LIKE
            //   wildcards; escape them (ESCAPE '!', ListGrid precedent).
            //   Unescaped, 'WD_' matched WDX's ':close2' reference and
            //   reversed another WO's GL while its invoice stayed issued.
            // - Reversed originals stay status 'posted' (immutability), so
            //   skip entries that already have a reversal: a reopen after a
            //   reclose otherwise re-selected close-1, reverse() raised
            //   Duplicate and the whole reopen rolled back.
            String closeLike = woNumber.replace("!", "!!")
                    .replace("%", "!%").replace("_", "!_") + ":close%";
            var entries = EngineDb.queryList(conn,
                    "SELECT e.journal_entry_id FROM journal_entries e"
                    + " WHERE e.shop_id = ? AND e.source_kind = 'workorder_close'"
                    + " AND (e.source_reference = ?"
                    + " OR e.source_reference LIKE ? ESCAPE '!')"
                    + " AND e.status = 'posted'"
                    + " AND NOT EXISTS (SELECT 1 FROM journal_entries r"
                    + " WHERE r.reverses_journal_entry_id = e.journal_entry_id)",
                    (RowMapper<Long>) rs -> rs.getLong(1),
                    shopId, woNumber, closeLike);
            for (Long entryId : entries) {
                poster.reverse(conn, entryId, LocalDate.now(),
                        "WO reopened: " + reason);
            }
            EngineDb.exec(conn,
                    "UPDATE work_orders SET status = 'open',"
                    + " completed_at = NULL WHERE work_order_id = ?", woId);
            EngineDb.exec(conn,
                    "INSERT INTO audit_events (entity_type, entity_id, action,"
                    + " origin, after_data) VALUES ('work_order', ?, 'update',"
                    + " 'errs', JSON_OBJECT('reopen_reason', ?))",
                    woId, reason);
            return null;
        });
    }

    /** Quick status set from the WO detail status combo (legacy
     *  frmWorkOrderSub Status field): a direct vocabulary update.
     *  The complete/reclose forms remain the only paths that post
     *  the close invoice + GL, and reopen() remains the path out of
     *  a completed state that reverses it. */
    public void setStatus(long woId, String status) {
        if (statusOptions().stream().noneMatch(o -> o.value().equals(status))) {
            throw new ErrsException.Validation("unknown work order status");
        }
        db.inTx(conn -> {
            lockWo(conn, woId);
            EngineDb.exec(conn, "UPDATE work_orders SET status = ?"
                    + " WHERE work_order_id = ? AND shop_id = ?",
                    status, woId, shopId);
            return null;
        });
    }

    /** One status combo option: the stored ck_work_order_status
     *  value with the legacy display label. The legacy list's
     *  Estimate / Parts Ordered / Wty on Cust CB / Special Order
     *  items have no ERRS status (estimates are their own module;
     *  the rest fold into In Work / On Hold). */
    public record StatusOption(String value, String label) {}

    public static List<StatusOption> statusOptions() {
        return List.of(
                new StatusOption("open", "Open"),
                new StatusOption("in_progress", "In Work"),
                new StatusOption("waiting", "On Hold"),
                new StatusOption("completed", "Completed"),
                new StatusOption("invoiced", "Invoice"),
                new StatusOption("closed", "Closed"),
                new StatusOption("void", "Void"));
    }

    /**
     * Soft-delete an OPEN wo with compensating inventory reversals for
     * consumed stock lines (corrected vs legacy hard-delete-no-restore).
     */
    public void deleteOpen(long woId, String reason) {
        db.inTx(conn -> {
            var wo = lockWo(conn, woId);
            String status = (String) wo.get("status");
            if (!List.of("open", "in_progress", "waiting").contains(status)) {
                throw new ErrsException.State(
                        "only open WOs can be deleted (status " + status + ")");
            }
            var parts = EngineDb.queryList(conn,
                    "SELECT p.work_order_part_id, p.part_id, p.quantity"
                    + " FROM work_order_parts p JOIN parts pt"
                    + " ON pt.part_id = p.part_id AND pt.stock_item = TRUE"
                    + " WHERE p.work_order_id = ?",
                    (RowMapper<Object[]>) rs -> new Object[]{
                            rs.getLong(1), rs.getLong(2),
                            rs.getBigDecimal(3)}, woId);
            for (Object[] p : parts) {
                inventory.reverseConsumption(conn, ((Number) p[1]).longValue(),
                        (BigDecimal) p[2], ((Number) p[0]).longValue(),
                        "WO deleted: " + reason);
            }
            EngineDb.exec(conn,
                    "UPDATE work_orders SET deleted_at = CURRENT_TIMESTAMP(6),"
                    + " status = 'void' WHERE work_order_id = ?", woId);
            EngineDb.exec(conn,
                    "INSERT INTO audit_events (entity_type, entity_id, action,"
                    + " origin, after_data) VALUES ('work_order', ?, 'delete',"
                    + " 'errs', JSON_OBJECT('reason', ?))", woId, reason);
            return null;
        });
    }

    /**
     * Legacy frmWOEstRevAdd / frmWOEstRevEdit (tblWOEstRev, corpus
     * 32965-33096 + 79790): record an estimate revision against a work
     * order — the contact method (cboContactHow: By Phone / By Fax /
     * In Person / By Mail, default By Phone), phone, approver name and
     * reason, plus the revised approved amount that replaces the WO
     * total at authorization time (legacy OrigAmt/RevisedAmt pair —
     * stored here as old_approved_amount/approved_amount on
     * work_order_authorizations). Legacy defaults the revision stamp to
     * Date()/Time(); a missing revised amount raises the legacy
     * validation "You must first enter a Revised amount."
     */
    public long authorizeEstimate(long woId, BigDecimal revisedAmount,
            String approvedBy, String contactMethod, String phone,
            String reason) {
        if (revisedAmount == null || revisedAmount.signum() < 0) {
            throw new ErrsException.Validation(
                    "You must first enter a Revised amount.");
        }
        String method = contactMethod == null || contactMethod.isBlank()
                ? "By Phone" : contactMethod.trim();
        if (!List.of("By Phone", "By Fax", "In Person", "By Mail")
                .contains(method)) {
            throw new ErrsException.Validation(
                    "contact method must be By Phone, By Fax, In Person"
                    + " or By Mail");
        }
        return db.inTx(conn -> {
            lockWo(conn, woId);
            BigDecimal old = displayTotals(conn, woId).grandTotal();
            return EngineDb.insertReturnKey(conn,
                    "INSERT INTO work_order_authorizations"
                    + " (work_order_id, authorized_at, authorized_by,"
                    + " contact_method, phone, old_approved_amount,"
                    + " approved_amount, reason)"
                    + " VALUES (?, CURRENT_TIMESTAMP(6), ?, ?, ?,"
                    + " ?, ?, ?)",
                    woId, blankToNull(approvedBy), method, blankToNull(phone),
                    old, revisedAmount, blankToNull(reason));
        });
    }

    /** Legacy frmWOEstRev datasheet: recorded revisions for a WO in
     *  authorization order (legacy LineNo order). */
    public List<Map<String, Object>> estRevisions(long woId) {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT authorization_id,"
                + " COALESCE(DATE_FORMAT(authorized_at,"
                + " '%c/%e/%Y %h:%i %p'), ''),"
                + " COALESCE(authorized_by, ''), COALESCE(contact_method,"
                + " ''), COALESCE(phone, ''), old_approved_amount,"
                + " approved_amount, COALESCE(reason, '')"
                + " FROM work_order_authorizations WHERE work_order_id = ?"
                + " ORDER BY authorized_at, authorization_id",
                rs -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("at", rs.getString(2));
                    m.put("approvedBy", rs.getString(3));
                    m.put("contactMethod", rs.getString(4));
                    m.put("phone", rs.getString(5));
                    m.put("oldAmount", rs.getBigDecimal(6));
                    m.put("newAmount", rs.getBigDecimal(7));
                    m.put("reason", rs.getString(8));
                    return m;
                }, woId));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void requireEditable(java.util.Map<String, Object> wo) {
        String status = (String) wo.get("status");
        if (!List.of("open", "in_progress", "waiting").contains(status)) {
            throw new ErrsException.State(
                    "WO not editable in status " + status);
        }
    }

    private java.util.Map<String, Object> lockWo(Connection conn, long woId)
            throws SQLException {
        return lockWo(conn, woId, false);
    }

    private java.util.Map<String, Object> lockWo(Connection conn, long woId, boolean textOnly)
            throws SQLException {
        var wo = EngineDb.queryRow(conn,
                "SELECT work_order_id, work_order_number, customer_id, status,"
                + " sales_tax_rate, tax_exempt FROM work_orders"
                + " WHERE work_order_id = ? AND shop_id = ? AND deleted_at IS NULL FOR UPDATE",
                woId, shopId);
        if (wo == null) {
            throw new ErrsException.Validation("unknown work order: " + woId);
        }
        if (!textOnly && "H2".equals(conn.getMetaData().getDatabaseProductName())
                && EngineDb.queryRow(conn,"SELECT work_order_id FROM mdb_work_totals WHERE work_order_id=?",woId)!=null)
            throw new ErrsException.State("Historical Autos2000 work order. Only complaint and recommendation edits are supported.");
        return wo;
    }

    private void touch(Connection conn, long woId) throws SQLException {
        EngineDb.exec(conn,
                "UPDATE work_orders SET updated_at = CURRENT_TIMESTAMP(6)"
                + " WHERE work_order_id = ?", woId);
    }

    private int nextLineNo(Connection conn, String table, String woCol,
                           long woId, String lineCol) throws SQLException {
        Integer max = EngineDb.querySingle(conn,
                "SELECT " + lineCol + " FROM " + table
                + " WHERE " + woCol + " = ? ORDER BY " + lineCol + " DESC LIMIT 1 FOR UPDATE",
                rs -> rs.getInt(1), woId);
        return (max == null ? 0 : max) + 1;
    }
}

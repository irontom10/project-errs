package net.errs.internal.purchasing;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsEngine;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import org.springframework.stereotype.Service;

/**
 * Purchasing: purchase orders and lines (legacy PO workflow).
 *
 * <p>PO master/line maintenance is document work (plain EngineDb). Stock
 * receipt is a financial mutation and goes through the engine ONLY
 * ({@code ApService.receivePoLine} -> {@code InventoryService} movement)
 * inside one engine transaction together with the PO status update, so a
 * failed receipt rolls back every movement of that operation. Received
 * quantity is DERIVED from inventory_movements (no mutable counter column,
 * errs_db design). Terminal close maps to schema status 'cancelled' —
 * errs_db_2_0 ck_po_status has no 'closed' value (reported gap).
 */
@Service
public class PurchasingService {

    /** UI buckets over the schema status set. */
    public static final List<String> OPEN_STATUSES =
            List.of("draft", "ordered", "partial");

    /** Column widths (errs_db_2 / portable-v1.sql parity). */
    private static final int PO_NUMBER_MAX = 80;    // varchar(80)
    private static final int DESCRIPTION_MAX = 500; // varchar(500)
    private static final int NOTES_MAX = 65535;     // TEXT

    private final DataSource ds;
    private final EngineHolder engines;

    public PurchasingService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    public record PoRow(long id, String number, long vendorId,
                        String vendor, String status, String bucket,
                        String ordered, String expected, String notes,
                        BigDecimal total) {}

    public record PoLine(long id, int lineNo, Long partId,
                         String partNumber, String description,
                         BigDecimal qtyOrdered, BigDecimal unitCost,
                         BigDecimal received, BigDecimal remaining,
                         String receivedDate) {}

    /** Legacy date boxes display M/D/YYYY; DB columns are
     * timestamp/date. */
    private static String fmtDate(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String d = raw.length() >= 10 ? raw.substring(0, 10) : raw;
        try {
            return java.time.LocalDate.parse(d).format(
                    java.time.format.DateTimeFormatter
                            .ofPattern("M/d/yyyy"));
        } catch (java.time.format.DateTimeParseException e) {
            return raw;
        }
    }

    private String shopId() {
        return String.valueOf(engines.engine().config().shopId());
    }

    private static String bucket(String status) {
        return switch (status) {
            case "received" -> "received";
            case "cancelled" -> "closed";
            default -> "open";
        };
    }

    private static String statusFilter(String bucket) {
        return switch (bucket == null ? "" : bucket) {
            case "open" -> " AND po.status IN ('draft','ordered','partial')";
            case "received" -> " AND po.status = 'received'";
            case "closed" -> " AND po.status = 'cancelled'";
            default -> "";
        };
    }

    public List<PoRow> list(String q, String bucket, int page, int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            List<PoRow> rows = EngineDb.queryList(c,
                    "SELECT po.purchase_order_id, po.purchase_order_number,"
                    + " po.vendor_id, v.name, po.status,"
                    + " COALESCE(CONCAT('', po.ordered_at), ''), COALESCE(CONCAT('', po.expected_at), ''),"
                    + " COALESCE(po.notes, '') FROM purchase_orders po"
                    + " JOIN vendors v ON v.vendor_id = po.vendor_id"
                    + " WHERE po.shop_id = ?" + statusFilter(bucket)
                    + " AND (po.purchase_order_number LIKE ? OR v.name LIKE ?)"
                    + " ORDER BY po.purchase_order_id DESC LIMIT ? OFFSET ?",
                    rs -> new PoRow(rs.getLong(1), rs.getString(2),
                            rs.getLong(3), rs.getString(4), rs.getString(5),
                            bucket(rs.getString(5)),
                            fmtDate(rs.getString(6)),
                            fmtDate(rs.getString(7)), rs.getString(8),
                            null),
                    Long.parseLong(shopId()), like, like, size, page * size);
            List<PoRow> out = new ArrayList<>();
            for (PoRow r : rows) {
                out.add(new PoRow(r.id(), r.number(), r.vendorId(),
                        r.vendor(), r.status(), r.bucket(), r.ordered(),
                        r.expected(), r.notes(), displayTotal(r.id())));
            }
            return out;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO list failed", e);
        }
    }

    public long count(String q, String bucket) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM purchase_orders po"
                    + " JOIN vendors v ON v.vendor_id = po.vendor_id"
                    + " WHERE po.shop_id = ?" + statusFilter(bucket)
                    + " AND (po.purchase_order_number LIKE ? OR v.name LIKE ?)",
                    rs -> rs.getLong(1), Long.parseLong(shopId()),
                    like, like);
            return n == null ? 0 : n;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO count failed", e);
        }
    }

    /** Grid columns for the Purchase Orders list. The PO id stays the
     *  link target and tie breaker, never a column. */
    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("number", "PO #", "text",
                        "po.purchase_order_number"),
                new ListGrid.Column("vendor", "Vendor", "text", "v.name"),
                new ListGrid.Column("status", "Status", "text",
                        "po.status"),
                new ListGrid.Column("ordered", "Ordered", "date",
                        "po.ordered_at"),
                new ListGrid.Column("expected", "Expected", "date",
                        "po.expected_at"),
                new ListGrid.Column("total", "Total", "number",
                        "(SELECT COALESCE(SUM(pol.quantity_ordered"
                        + " * pol.unit_cost), 0)"
                        + " FROM purchase_order_lines pol"
                        + " WHERE pol.purchase_order_id"
                        + " = po.purchase_order_id)"));
    }

    /** Paged PO list: COUNT and rows share ONE predicate (bucket scope
     *  plus the general search), sorting applies before LIMIT and
     *  purchase_order_id is the unique tie breaker. Display totals keep
     *  the Money-rounded per-line math of the legacy list. */
    public ListGrid.Page<PoRow> gridPage(String bucket, int page,
                                         int size,
                                         Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = listColumns();
        var sort = ListGrid.sort(form, columns, "number");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "po.purchase_order_id");
        String q = form.get("q") == null ? "" : form.get("q").trim();
        String predicate = " FROM purchase_orders po"
                + " JOIN vendors v ON v.vendor_id = po.vendor_id"
                + " WHERE po.shop_id = ?" + statusFilter(bucket)
                + " AND (po.purchase_order_number LIKE ? OR v.name"
                + " LIKE ?)" + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(Long.parseLong(shopId()));
        String like = "%" + q + "%";
        args.add(like);
        args.add(like);
        args.addAll(filters.args());
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<PoRow> rows = EngineDb.queryList(c,
                    "SELECT po.purchase_order_id, po.purchase_order_number,"
                    + " po.vendor_id, v.name, po.status,"
                    + " COALESCE(CONCAT('', po.ordered_at), ''),"
                    + " COALESCE(CONCAT('', po.expected_at), ''),"
                    + " COALESCE(po.notes, '')" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new PoRow(rs.getLong(1), rs.getString(2),
                            rs.getLong(3), rs.getString(4), rs.getString(5),
                            bucket(rs.getString(5)),
                            fmtDate(rs.getString(6)),
                            fmtDate(rs.getString(7)), rs.getString(8),
                            null),
                    params.toArray());
            List<PoRow> out = new ArrayList<>();
            for (PoRow r : rows) {
                out.add(new PoRow(r.id(), r.number(), r.vendorId(),
                        r.vendor(), r.status(), r.bucket(), r.ordered(),
                        r.expected(), r.notes(), displayTotal(r.id())));
            }
            return new ListGrid.Page<>(out, total, actual, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO grid failed", e);
        }
    }

    /** Display-only extended cost of a PO (Money math, never posted). */
    private BigDecimal displayTotal(long poId) {
        try (Connection c = ds.getConnection()) {
            List<Map<String, Object>> lines = EngineDb.queryList(c,
                    "SELECT quantity_ordered, unit_cost"
                    + " FROM purchase_order_lines WHERE purchase_order_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("qty", rs.getBigDecimal(1));
                        m.put("cost", rs.getBigDecimal(2));
                        return m;
                    }, poId);
            BigDecimal sum = BigDecimal.ZERO;
            for (Map<String, Object> l : lines) {
                sum = sum.add(Money.product((BigDecimal) l.get("qty"),
                        (BigDecimal) l.get("cost")));
            }
            return Money.round2(sum);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO total failed", e);
        }
    }

    /** Legacy window edits Comments + Due Date in place. */
    public void updateNotes(long poId, String notes, String expectedAt) {
        engines.engine().db().inTx(conn -> {
            java.sql.Date due = date(expectedAt);
            // QA F4 width contract: notes TEXT (65535 bytes, counted
            // in UTF-8 — utf8mb4).
            final String trimmed = notes == null ? "" : notes.trim();
            capText(trimmed, NOTES_MAX, "notes");
            try (java.sql.PreparedStatement ps = conn.prepareStatement(
                    due == null
                            // Notes-only save (blank date): any caller
                            // shape that posts notes without the date
                            // field must keep the existing due date
                            // instead of nulling it.
                            ? "UPDATE purchase_orders SET notes = ?"
                            + " WHERE purchase_order_id = ? AND shop_id = ?"
                            : "UPDATE purchase_orders SET notes = ?,"
                            + " expected_at = CASE WHEN CAST(expected_at AS DATE) = ?"
                            + " THEN expected_at ELSE ? END"
                            + " WHERE purchase_order_id = ? AND shop_id = ?")) {
                ps.setString(1, trimmed);
                if (due == null) {
                    ps.setLong(2, poId);
                    ps.setLong(3, engines.engine().config().shopId());
                } else {
                    // Preserve time-of-day when only the notes changed.
                    ps.setDate(2, due);
                    ps.setDate(3, due);
                    ps.setLong(4, poId);
                    ps.setLong(5, engines.engine().config().shopId());
                }
                int updated = ps.executeUpdate();
                if (updated == 0) {
                    throw new net.errs.engine.ErrsException.NotFound(
                            "po not found: " + poId);
                }
                return updated;
            } catch (java.sql.SQLException e) {
                throw new net.errs.engine.ErrsException.Invariant(
                        "po notes failed: " + e.getMessage(), e);
            }
        });
    }

    /** Head + lines with derived received/remaining quantities. */
    /** Legacy "Calculate Parts and Payments" (vm/shots/ap14.png):
     * refresh catalog-line unit costs from the PO vendor's last cost.
     * The legacy average-cost update prompt mutates vendor costs;
     * ERRS never mutates vendor costs (kb/13 delta). */
    public void recalculate(long poId) {
        engines.engine().db().inTx(conn -> {
            try (java.sql.PreparedStatement ps = conn.prepareStatement(
                    "UPDATE purchase_order_lines pol"
                    + " JOIN vendor_parts vp ON vp.part_id = pol.part_id"
                    + " JOIN purchase_orders po"
                    + " ON po.purchase_order_id = pol.purchase_order_id"
                    + " AND po.vendor_id = vp.vendor_id"
                    + " SET pol.unit_cost = vp.last_unit_cost"
                    + " WHERE pol.purchase_order_id = ?"
                    + " AND pol.part_id IS NOT NULL"
                    + " AND vp.last_unit_cost IS NOT NULL")) {
                ps.setLong(1, poId);
                return ps.executeUpdate();
            } catch (java.sql.SQLException e) {
                throw new net.errs.engine.ErrsException.Invariant(
                        "calculate failed: " + e.getMessage(), e);
            }
        });
    }

    public Map<String, Object> get(long poId) {
        try (Connection c = ds.getConnection()) {
            Map<String, Object> head = EngineDb.querySingle(c,
                    "SELECT po.purchase_order_id, po.purchase_order_number,"
                    + " po.vendor_id, v.name, po.status,"
                    + " COALESCE(CONCAT('', po.ordered_at), ''), po.expected_at,"
                    + " COALESCE(po.notes, '') FROM purchase_orders po"
                    + " JOIN vendors v ON v.vendor_id = po.vendor_id"
                    + " WHERE po.purchase_order_id = ? AND po.shop_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("vendorId", rs.getLong(3));
                        m.put("vendor", rs.getString(4));
                        m.put("status", rs.getString(5));
                        m.put("ordered", fmtDate(rs.getString(6)));
                        m.put("expected", rs.getDate(7));
                        m.put("notes", rs.getString(8));
                        return m;
                    }, poId, Long.parseLong(shopId()));
            if (head == null) {
                throw new ErrsException.NotFound(
                        "purchase order not found: " + poId);
            }
            head.put("bucket", bucket((String) head.get("status")));
            head.put("lines", lines(c, poId));
            head.put("total", displayTotal(poId));
            return head;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO get failed", e);
        }
    }

    private List<PoLine> lines(Connection c, long poId) throws SQLException {
        return EngineDb.queryList(c,
                "SELECT l.purchase_order_line_id, l.line_number, l.part_id,"
                + " COALESCE(p.part_number, ''), l.description,"
                + " l.quantity_ordered, l.unit_cost,"
                + " COALESCE((SELECT SUM(m.quantity_change)"
                + " FROM inventory_movements m"
                + " WHERE m.purchase_order_line_id ="
                + " l.purchase_order_line_id), 0),"
                + " (SELECT MAX(m.occurred_at)"
                + " FROM inventory_movements m"
                + " WHERE m.purchase_order_line_id ="
                + " l.purchase_order_line_id)"
                + " FROM purchase_order_lines l"
                + " LEFT JOIN parts p ON p.part_id = l.part_id"
                + " WHERE l.purchase_order_id = ? ORDER BY l.line_number",
                rs -> {
                    BigDecimal qty = rs.getBigDecimal(6);
                    BigDecimal received = rs.getBigDecimal(8);
                    java.sql.Timestamp rec = rs.getTimestamp(9);
                    return new PoLine(rs.getLong(1), rs.getInt(2),
                            rs.getObject(3) == null ? null
                                    : rs.getLong(3),
                            rs.getString(4), rs.getString(5), qty,
                            rs.getBigDecimal(7), received,
                            qty.subtract(received),
                            rec == null ? ""
                                    : rec.toLocalDateTime().toLocalDate()
                                            .format(java.time.format
                                                    .DateTimeFormatter
                                                    .ofPattern("M/d/yyyy")));
                }, poId);
    }

    /** PO picker for forms/dropdowns (shop-scoped). */
    public List<Map<String, Object>> pick() {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT purchase_order_id, purchase_order_number,"
                    + " status FROM purchase_orders WHERE shop_id = ?"
                    + " ORDER BY purchase_order_id DESC LIMIT 200",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        return m;
                    }, Long.parseLong(shopId()));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO pick failed", e);
        }
    }

    /** Next sequential PO number for the shop (legacy-style prefix). */
    public String nextPoNumber() {
        return engines.engine().readTx(conn -> {
            Long max = EngineDb.querySingle(conn,
                    "SELECT COALESCE(MAX(purchase_order_id), 0)"
                    + " FROM purchase_orders WHERE shop_id = ?",
                    rs -> rs.getLong(1), Long.parseLong(shopId()));
            return String.format("PO-%06d", (max == null ? 0 : max) + 1);
        });
    }

    /** Creates a PO (status 'ordered') with its lines, atomically. */
    public long create(Map<String, String> head,
                       List<Map<String, String>> lineForms) {
        long vendorId = parseId(head.get("vendorId"), "vendorId");
        requireVendor(vendorId);
        String requested = cap(blank(head.get("poNumber")),
                PO_NUMBER_MAX, "poNumber");
        final String number = requested != null ? requested
                : nextPoNumber();
        if (lineForms == null || lineForms.isEmpty()) {
            throw new ErrsException.Validation(
                    "purchase order requires at least one line");
        }
        List<Map<String, String>> normalized = new ArrayList<>();
        for (Map<String, String> f : lineForms) {
            normalized.add(normalizeLine(f));
        }
        return engines.engine().db().inTx(conn -> {
            long poId;
            try {
                poId = EngineDb.insertReturnKey(conn,
                        "INSERT INTO purchase_orders (shop_id, vendor_id,"
                        + " purchase_order_number, status, ordered_at,"
                        + " expected_at, notes) VALUES (?, ?, ?,"
                        + " 'ordered', NOW(6), ?, ?)",
                        Long.parseLong(shopId()), vendorId, number,
                        date(head.get("expectedAt")),
                        capText(blank(head.get("notes")), NOTES_MAX,
                                "notes"));
            } catch (SQLException e) {
                if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                    throw new ErrsException.Duplicate(
                            "PO number already exists: " + number);
                }
                throw e;
            }
            int lineNo = 0;
            for (Map<String, String> f : normalized) {
                insertLine(conn, poId, ++lineNo, f);
            }
            return poId;
        });
    }

    /** Adds a line to an open PO. */
    public long addLine(long poId, Map<String, String> f) {
        requireOpen(poId);
        Map<String, String> norm = normalizeLine(f);
        return engines.engine().db().inTx(conn -> {
            int lineNo = nextLineNo(conn, poId);
            return insertLine(conn, poId, lineNo, norm);
        });
    }

    /** Deletes an unreceived line of an open PO. */
    public void deleteLine(long poId, long lineId) {
        requireOpen(poId);
        engines.engine().db().inTx(conn -> {
            requireLine(conn, poId, lineId);
            Long moves = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM inventory_movements"
                    + " WHERE purchase_order_line_id = ?",
                    rs -> rs.getLong(1), lineId);
            if (moves != null && moves > 0) {
                throw new ErrsException.State(
                        "PO line already received; movements are"
                        + " append-only and cannot be removed");
            }
            EngineDb.exec(conn, "DELETE FROM purchase_order_lines"
                    + " WHERE purchase_order_line_id = ?"
                    + " AND purchase_order_id = ?", lineId, poId);
            return null;
        });
    }

    /**
     * Receive one PO line into stock through the engine inventory ledger.
     * Idempotent per line: a fully-received line replays as Duplicate and
     * writes nothing (checked before PO-status gating so replays of a
     * completed PO are idempotent too); over-receipt and part-less lines
     * are Validation.
     */
    public Map<String, Object> receive(long poId, Long lineId,
                                       BigDecimal qty) {
        ErrsEngine engine = engines.engine();
        return engine.readTx(conn -> {
            String status = requirePoStatus(conn, poId);
            if (lineId == null) {
                if (!OPEN_STATUSES.contains(status)) {
                    throw new ErrsException.State(
                            "purchase order " + poId + " is not open"
                            + " (status " + status + ")");
                }
                return receiveAllLines(conn, engine, poId, status);
            }
            requireLine(conn, poId, lineId);
            PoLine line = lineOf(conn, lineId);
            BigDecimal received = line.received();
            if (received.compareTo(line.qtyOrdered()) >= 0) {
                throw new ErrsException.Duplicate(
                        "PO line already fully received: " + lineId);
            }
            if (!OPEN_STATUSES.contains(status)) {
                throw new ErrsException.State(
                        "purchase order " + poId + " is not open (status "
                        + status + ")");
            }
            if (qty == null || qty.signum() <= 0) {
                throw new ErrsException.Validation(
                        "receive quantity must be > 0");
            }
            if (received.add(qty).compareTo(line.qtyOrdered()) > 0) {
                throw new ErrsException.Validation(
                        "over-receipt: line " + lineId + " ordered "
                        + line.qtyOrdered() + ", already received "
                        + received + ", requested " + qty);
            }
            if (line.partId() == null) {
                throw new ErrsException.Validation(
                        "PO line " + lineId + " has no part reference:"
                        + " free-description lines cannot be received"
                        + " into stock");
            }
            engine.ap().receivePoLine(conn, lineId, qty);
            String newStatus = refreshStatus(conn, poId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("poId", poId);
            out.put("lineId", lineId);
            out.put("received", qty);
            out.put("poStatus", newStatus);
            return out;
        });
    }

    /** Closes an open PO (schema terminal status 'cancelled'). */
    public void close(long poId) {
        engines.engine().db().inTx(conn -> {
            requireOpenStatus(conn, poId);
            EngineDb.exec(conn,
                    "UPDATE purchase_orders SET status = 'cancelled'"
                    + " WHERE purchase_order_id = ? AND shop_id = ?",
                    poId, Long.parseLong(shopId()));
            return null;
        });
    }

    // ---- internals --------------------------------------------------

    private Map<String, Object> receiveAllLines(Connection conn,
                                                ErrsEngine engine,
                                                long poId, String status)
            throws SQLException {
        List<PoLine> lines = lines(conn, poId);
        List<Map<String, Object>> received = new ArrayList<>();
        for (PoLine l : lines) {
            if (l.received().compareTo(l.qtyOrdered()) >= 0) {
                continue; // idempotent skip: line already complete
            }
            if (l.partId() == null) {
                throw new ErrsException.Validation(
                        "PO line " + l.id() + " has no part reference:"
                        + " receive-all cannot post stock for free"
                        + " description lines");
            }
            engine.ap().receivePoLine(conn, l.id(), l.remaining());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineId", l.id());
            m.put("received", l.remaining());
            received.add(m);
        }
        if (received.isEmpty()) {
            throw new ErrsException.State(
                    "PO " + poId + " has no receivable lines (status "
                    + status + ")");
        }
        String newStatus = refreshStatus(conn, poId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("poId", poId);
        out.put("receivedLines", received);
        out.put("poStatus", newStatus);
        return out;
    }

    /** Recomputes PO status from derived line receipts. */
    private String refreshStatus(Connection conn, long poId)
            throws SQLException {
        List<PoLine> lines = lines(conn, poId);
        boolean all = !lines.isEmpty();
        for (PoLine l : lines) {
            if (l.received().compareTo(l.qtyOrdered()) < 0) {
                all = false;
            }
        }
        String status = all ? "received" : "partial";
        EngineDb.exec(conn,
                "UPDATE purchase_orders SET status = ?"
                + " WHERE purchase_order_id = ? AND shop_id = ?",
                status, poId, Long.parseLong(shopId()));
        return status;
    }

    private PoLine lineOf(Connection conn, long lineId) throws SQLException {
        PoLine l = EngineDb.querySingle(conn,
                "SELECT l.purchase_order_line_id, l.line_number, l.part_id,"
                + " COALESCE(p.part_number, ''), l.description,"
                + " l.quantity_ordered, l.unit_cost,"
                + " COALESCE((SELECT SUM(m.quantity_change)"
                + " FROM inventory_movements m"
                + " WHERE m.purchase_order_line_id ="
                + " l.purchase_order_line_id), 0),"
                + " (SELECT MAX(m.occurred_at)"
                + " FROM inventory_movements m"
                + " WHERE m.purchase_order_line_id ="
                + " l.purchase_order_line_id)"
                + " FROM purchase_order_lines l"
                + " LEFT JOIN parts p ON p.part_id = l.part_id"
                + " WHERE l.purchase_order_line_id = ?",
                rs -> {
                    BigDecimal qty = rs.getBigDecimal(6);
                    BigDecimal received = rs.getBigDecimal(8);
                    java.sql.Timestamp rec = rs.getTimestamp(9);
                    return new PoLine(rs.getLong(1), rs.getInt(2),
                            rs.getObject(3) == null ? null
                                    : rs.getLong(3),
                            rs.getString(4), rs.getString(5), qty,
                            rs.getBigDecimal(7), received,
                            qty.subtract(received),
                            rec == null ? ""
                                    : rec.toLocalDateTime().toLocalDate()
                                            .format(java.time.format
                                                    .DateTimeFormatter
                                                    .ofPattern("M/d/yyyy")));
                }, lineId);
        if (l == null) {
            throw new ErrsException.NotFound(
                    "PO line not found: " + lineId);
        }
        return l;
    }

    private void requireLine(Connection conn, long poId, long lineId)
            throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM purchase_order_lines"
                + " WHERE purchase_order_line_id = ?"
                + " AND purchase_order_id = ?",
                rs -> rs.getLong(1), lineId, poId);
        if (n == null || n == 0) {
            throw new ErrsException.NotFound(
                    "PO line " + lineId + " not on order " + poId);
        }
    }

    private String requirePoStatus(Connection conn, long poId)
            throws SQLException {
        String status = EngineDb.querySingle(conn,
                "SELECT status FROM purchase_orders"
                + " WHERE purchase_order_id = ? AND shop_id = ?",
                rs -> rs.getString(1), poId, Long.parseLong(shopId()));
        if (status == null) {
            throw new ErrsException.NotFound(
                    "purchase order not found: " + poId);
        }
        return status;
    }

    private String requireOpenStatus(Connection conn, long poId)
            throws SQLException {
        String status = requirePoStatus(conn, poId);
        if (!OPEN_STATUSES.contains(status)) {
            throw new ErrsException.State(
                    "purchase order " + poId + " is not open (status "
                    + status + ")");
        }
        return status;
    }

    private void requireOpen(long poId) {
        try (Connection c = ds.getConnection()) {
            requireOpenStatus(c, poId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO status check failed", e);
        }
    }

    private int nextLineNo(Connection conn, long poId) throws SQLException {
        Long max = EngineDb.querySingle(conn,
                "SELECT COALESCE(MAX(line_number), 0)"
                + " FROM purchase_order_lines WHERE purchase_order_id = ?",
                rs -> rs.getLong(1), poId);
        return (max == null ? 0 : max.intValue()) + 1;
    }

    /** Validates one line form (part resolution, qty, cost) and inserts. */
    private Map<String, String> normalizeLine(Map<String, String> f) {
        Map<String, String> out = new LinkedHashMap<>();
        Long partId = parseIdOrNull(f.get("partId"), "partId");
        String partNumber = blank(f.get("partNumber"));
        if (partId == null && partNumber != null) {
            partId = resolvePart(partNumber);
        }
        String description = blank(f.get("description"));
        if (partId != null) {
            // FIXES-FK: a raw partId must exist before insert —
            // fk_po_line_part is a 400 at the edge, never a 500.
            String catalog = partDescription(partId);
            if (catalog == null) {
                throw new ErrsException.Validation(
                        "unknown part id " + partId);
            }
            if (description == null) {
                description = catalog;
            }
        }
        if (description == null) {
            throw new ErrsException.Validation(
                    "PO line requires a description (or a part number"
                    + " that resolves to one)");
        }
        description = cap(description, DESCRIPTION_MAX, "description");
        BigDecimal qty = decimal(f.get("quantity"), "quantity");
        if (qty.signum() <= 0) {
            throw new ErrsException.Validation(
                    "PO line quantity must be > 0");
        }
        // QA F4 width contract: quantity_ordered DECIMAL(18,4);
        // overflow is a Validation, never a database Invariant.
        qty = Money.fitWidth(qty, 18, 4, "quantity");
        BigDecimal cost = f.get("unitCost") == null
                || f.get("unitCost").isBlank()
                ? BigDecimal.ZERO
                : decimal(f.get("unitCost"), "unitCost");
        if (cost.signum() < 0) {
            throw new ErrsException.Validation(
                    "PO line unit cost must be >= 0");
        }
        // QA F4 width contract: unit_cost DECIMAL(19,4).
        cost = Money.fitWidth(cost, 19, 4, "unitCost");
        out.put("partId", partId == null ? null : String.valueOf(partId));
        out.put("description", description);
        out.put("quantity", qty.toPlainString());
        out.put("unitCost", cost.toPlainString());
        return out;
    }

    private long insertLine(Connection conn, long poId, int lineNo,
                            Map<String, String> f) throws SQLException {
        return EngineDb.insertReturnKey(conn,
                "INSERT INTO purchase_order_lines (purchase_order_id,"
                + " line_number, part_id, description, quantity_ordered,"
                + " unit_cost) VALUES (?, ?, ?, ?, ?, ?)",
                poId, lineNo,
                parseIdOrNull(f.get("partId"), "partId"),
                f.get("description"),
                decimal(f.get("quantity"), "quantity"),
                decimal(f.get("unitCost"), "unitCost"));
    }

    private Long resolvePart(String partNumber) {
        try (Connection c = ds.getConnection()) {
            Long id = EngineDb.querySingle(c,
                    "SELECT part_id FROM parts WHERE part_number = ?",
                    rs -> rs.getLong(1), partNumber);
            if (id == null) {
                throw new ErrsException.Validation(
                        "unknown part number: " + partNumber);
            }
            return id;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("part lookup failed", e);
        }
    }

    private String partDescription(long partId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT description FROM parts WHERE part_id = ?",
                    rs -> rs.getString(1), partId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("part lookup failed", e);
        }
    }

    private void requireVendor(long vendorId) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendors WHERE vendor_id = ?",
                    rs -> rs.getLong(1), vendorId);
            if (n == null || n == 0) {
                throw new ErrsException.Validation(
                        "vendor not found: " + vendorId);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vendor lookup failed", e);
        }
    }

    private static long parseId(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new ErrsException.Validation(field + " required");
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + v);
        }
    }

    private static Long parseIdOrNull(String v, String field) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + v);
        }
    }

    private static BigDecimal decimal(String v, String field) {
        try {
            return Money.parse(v == null ? "" : v);
        } catch (ErrsException.Validation e) {
            throw new ErrsException.Validation(field + ": "
                    + e.getMessage());
        }
    }

    /** Strict YYYY-MM-DD parse (QA F9: no lenient rollover — 2026-02-30
     *  is a rejected input, never a silently stored 2026-03-02) within
     *  the MariaDB DATETIME range 1000-01-01 .. 9999-12-31 (java.sql
     *  Date happily parses year 1; the column does not accept it). */
    private static java.sql.Date date(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        java.time.LocalDate d;
        try {
            d = java.time.LocalDate.parse(s.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ErrsException.Validation(
                    "invalid date (expected YYYY-MM-DD): " + s);
        }
        if (d.isBefore(java.time.LocalDate.of(1000, 1, 1))
                || d.isAfter(java.time.LocalDate.of(9999, 12, 31))) {
            throw new ErrsException.Validation(
                    "date out of range (1000-01-01..9999-12-31): " + s);
        }
        return java.sql.Date.valueOf(d);
    }

    private static String blank(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    /** QA-7/F4: text within the column width (house QA-3 cap); null
     *  passes through (blank already normalized upstream). VARCHAR
     *  columns count characters. */
    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    /** QA-7/F4: TEXT columns count BYTES (utf8mb4: up to 3 per
     *  character), never characters — cap the encoded length; null
     *  passes through. */
    private static String capText(String s, int maxBytes, String field) {
        if (s != null && s.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length
                > maxBytes) {
            throw new ErrsException.Validation(
                    field + " too long (max " + maxBytes + " bytes)");
        }
        return s;
    }
}
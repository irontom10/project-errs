package net.errs.internal.ap;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.ap.ApService.Allocation;
import net.errs.engine.ap.ApService.BillLine;
import net.errs.engine.ap.ApService.BillResult;
import net.errs.engine.ap.ApService.PaymentResult;
import net.errs.internal.vendor.VendorService;
import org.springframework.stereotype.Service;

/**
 * Accounts payable module (legacy AP Detail / frmAPPayMult parity).
 *
 * <p>Bill posting and payment allocation are financial mutations and go
 * through the engine ONLY ({@code ApService.postBill} / {@code payBills}:
 * double-entry posting, per-bill allocation ceilings, unique-reference
 * idempotency). This service reads historical rows and assembles engine
 * inputs; it never recomputes allocations or balances itself.
 *
 * <p>Legacy T9 (kb/08 §5.5): the legacy AP close posted a net-zero COA 16
 * marker pair and one tblAPPayments row per Apply click. ERRS posts a real
 * Dr expense / Cr AP entry per bill and one vendor_payments row per Apply,
 * with allocations by FK (engine corrections, ApService javadoc).
 */
@Service
public class ApModuleService {

    private final DataSource ds;
    private final EngineHolder engines;
    private final VendorService vendors;

    public ApModuleService(DataSource ds, EngineHolder engines,
                           VendorService vendors) {
        this.ds = ds;
        this.engines = engines;
        this.vendors = vendors;
    }

    /** One bill line input (module form/JSON -> engine BillLine). */
    public record BillLineInput(Long partId, String description,
                                BigDecimal quantity, BigDecimal unitCost) {}

    /** One payment allocation input. */
    public record AllocationInput(long vendorBillId, BigDecimal amount) {}

    /** Full payment input; allocations must sum to amount (engine). */
    public record PaymentInput(long vendorId, BigDecimal amount,
                               String method, LocalDateTime paidAt,
                               String reference,
                               List<AllocationInput> allocations) {}

    public record BillRow(long id, long vendorId, String vendor,
                          String invoiceNumber, String billDate,
                          String dueDate, Integer ageDays, BigDecimal total,
                          BigDecimal paid, BigDecimal balance,
                          String status) {}

    private long shopId() {
        return engines.engine().config().shopId();
    }

    /** Centralized bill allocation derivation (module-owned; the
     *  engine owns the vendor-level balance expression instead). */
    private static final String ALLOCATED =
            "COALESCE((SELECT SUM(a.amount)"
            + " FROM vendor_payment_allocations a"
            + " WHERE a.vendor_bill_id = b.vendor_bill_id), 0)";

    private static BillRow mapBillRow(java.sql.ResultSet rs)
            throws SQLException {
        BigDecimal total = rs.getBigDecimal(8);
        BigDecimal paid = rs.getBigDecimal(9);
        Object age = rs.getObject(7);
        return new BillRow(rs.getLong(1), rs.getLong(2),
                rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6),
                age == null ? null : ((Number) age).intValue(),
                total, paid,
                Money.nz(total).subtract(paid),
                rs.getString(10));
    }

    // ---- reads -------------------------------------------------------

    /** AP detail grid: bills with derived paid/balance and age. */
    public List<BillRow> bills(String q, String statusFilter, int page,
                               int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String statusSql = switch (statusFilter == null ? "" : statusFilter) {
            case "paid" -> " AND b.status = 'paid'";
            case "void" -> " AND b.status = 'void'";
            case "all" -> "";
            default -> " AND b.status = 'posted'";
        };
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT b.vendor_bill_id, b.vendor_id, v.name,"
                    + " COALESCE(b.vendor_invoice_number, ''),"
                    + " COALESCE(CONCAT('', b.bill_date), ''), COALESCE(CONCAT('', b.due_date), ''),"
                    + " TIMESTAMPDIFF(DAY, DATE(b.bill_date), CURDATE()), b.total_amount,"
                    + " " + ALLOCATED + ","
                    + " b.status FROM vendor_bills b"
                    + " JOIN vendors v ON v.vendor_id = b.vendor_id"
                    + " WHERE b.shop_id = ?" + statusSql
                    + " AND (v.name LIKE ?"
                    + " OR COALESCE(b.vendor_invoice_number, '') LIKE ?)"
                    + " ORDER BY b.bill_date, b.vendor_bill_id DESC"
                    + " LIMIT ? OFFSET ?",
                    ApModuleService::mapBillRow,
                    shopId(), like, like, size,
                    (long) Math.max(0, page) * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP bill list failed", e);
        }
    }

    /** Shared list grid columns for the AP detail grid. The primary
     *  key stays a routing value and tie breaker only. */
    public static List<ListGrid.Column> billColumns() {
        return List.of(
                new ListGrid.Column("vendor", "Vendor", "text", "v.name"),
                new ListGrid.Column("invoiceNumber", "Invoice #", "text",
                        "COALESCE(b.vendor_invoice_number, '')"),
                new ListGrid.Column("billDate", "Bill Date", "date",
                        "b.bill_date"),
                new ListGrid.Column("dueDate", "Due Date", "date",
                        "b.due_date"),
                new ListGrid.Column("age", "Age", "number",
                        "TIMESTAMPDIFF(DAY, DATE(b.bill_date), CURDATE())"),
                new ListGrid.Column("total", "Total", "number",
                        "b.total_amount"),
                new ListGrid.Column("paid", "Paid", "number", ALLOCATED),
                new ListGrid.Column("balance", "Balance", "number",
                        "b.total_amount - " + ALLOCATED),
                new ListGrid.Column("status", "Status", "text",
                        "b.status"));
    }

    /** One page of AP bills. The legacy status dropdown and q search
     *  feed ONE predicate shared by the count and the row query;
     *  sorting applies before LIMIT with the bill id as the unique
     *  tie breaker. Page is 1-based (the legacy method stays 0-based
     *  for the API). */
    public ListGrid.Page<BillRow> billsGridPage(String q, String status,
                                                int page, int size,
                                                Map<String, String> form) {
        String st = status == null || status.isBlank()
                ? "open" : status.trim();
        if (!List.of("open", "paid", "void", "all").contains(st)) {
            throw new ErrsException.Validation(
                    "unknown bill status: " + status);
        }
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = billColumns();
        var sort = ListGrid.sort(form, columns, "billDate");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "b.vendor_bill_id");
        String statusSql = switch (st) {
            case "paid" -> " AND b.status = 'paid'";
            case "void" -> " AND b.status = 'void'";
            case "all" -> "";
            default -> " AND b.status = 'posted'";
        };
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE b.shop_id = ?" + statusSql
                + " AND (COALESCE(v.name, '') LIKE ? ESCAPE '!'"
                + " OR COALESCE(b.vendor_invoice_number, '') LIKE ?"
                + " ESCAPE '!')" + filters.sql();
        List<Object> args = new ArrayList<>(List.of(shopId(), like, like));
        args.addAll(filters.args());
        String base = " FROM vendor_bills b"
                + " JOIN vendors v ON v.vendor_id = b.vendor_id"
                + predicate;
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(c,
                    "SELECT b.vendor_bill_id, b.vendor_id, v.name,"
                    + " COALESCE(b.vendor_invoice_number, ''),"
                    + " COALESCE(CONCAT('', b.bill_date), ''), COALESCE(CONCAT('', b.due_date), ''),"
                    + " TIMESTAMPDIFF(DAY, DATE(b.bill_date), CURDATE()), b.total_amount,"
                    + " " + ALLOCATED + ", b.status" + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    ApModuleService::mapBillRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP bill grid failed", e);
        }
    }

    public long count(String q, String statusFilter) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String statusSql = switch (statusFilter == null ? "" : statusFilter) {
            case "paid" -> " AND b.status = 'paid'";
            case "void" -> " AND b.status = 'void'";
            case "all" -> "";
            default -> " AND b.status = 'posted'";
        };
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendor_bills b"
                    + " JOIN vendors v ON v.vendor_id = b.vendor_id"
                    + " WHERE b.shop_id = ?" + statusSql
                    + " AND (v.name LIKE ?"
                    + " OR COALESCE(b.vendor_invoice_number, '') LIKE ?)",
                    rs -> rs.getLong(1), shopId(), like, like);
            return n == null ? 0 : n;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP bill count failed", e);
        }
    }

    /** Bill head + lines + allocations (payment provenance). */
    public Map<String, Object> bill(long billId) {
        try (Connection c = ds.getConnection()) {
            Map<String, Object> head = EngineDb.querySingle(c,
                    "SELECT b.vendor_bill_id, b.vendor_id, v.name,"
                    + " COALESCE(b.vendor_invoice_number, ''),"
                    + " COALESCE(CONCAT('', b.bill_date), ''), COALESCE(CONCAT('', b.due_date), ''),"
                    + " TIMESTAMPDIFF(DAY, DATE(b.bill_date), CURDATE()), b.status,"
                    + " b.subtotal, b.tax_amount, b.total_amount,"
                    + " b.purchase_order_id FROM vendor_bills b"
                    + " JOIN vendors v ON v.vendor_id = b.vendor_id"
                    + " WHERE b.vendor_bill_id = ? AND b.shop_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("vendorId", rs.getLong(2));
                        m.put("vendor", rs.getString(3));
                        m.put("invoiceNumber", rs.getString(4));
                        m.put("billDate", rs.getString(5));
                        m.put("dueDate", rs.getString(6));
                        m.put("ageDays", rs.getObject(7));
                        m.put("status", rs.getString(8));
                        m.put("subtotal", rs.getBigDecimal(9));
                        m.put("tax", rs.getBigDecimal(10));
                        m.put("total", rs.getBigDecimal(11));
                        m.put("purchaseOrderId", rs.getObject(12));
                        return m;
                    }, billId, shopId());
            if (head == null) {
                throw new ErrsException.NotFound(
                        "vendor bill not found: " + billId);
            }
            // Business identifier in the heading, never the primary
            // key (identifier rule); imported bills without an invoice
            // number keep the generic title.
            String invNumber = (String) head.get("invoiceNumber");
            head.put("title", invNumber == null || invNumber.isBlank()
                    ? "Vendor Bill" : "Vendor Bill " + invNumber);
            head.put("lines", EngineDb.queryList(c,
                    "SELECT l.line_number, COALESCE(l.part_id, 0),"
                    + " COALESCE(p.part_number, ''), l.description,"
                    + " l.quantity, l.unit_cost, l.line_total"
                    + " FROM vendor_bill_lines l"
                    + " LEFT JOIN parts p ON p.part_id = l.part_id"
                    + " WHERE l.vendor_bill_id = ? ORDER BY l.line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("partId", rs.getLong(2) == 0 ? null
                                : rs.getLong(2));
                        m.put("partNumber", rs.getString(3));
                        m.put("description", rs.getString(4));
                        m.put("qty", rs.getBigDecimal(5));
                        m.put("cost", rs.getBigDecimal(6));
                        m.put("total", rs.getBigDecimal(7));
                        return m;
                    }, billId));
            head.put("allocations", EngineDb.queryList(c,
                    "SELECT a.amount, p.vendor_payment_id,"
                    + " COALESCE(CONCAT('', p.paid_at), ''), p.payment_method,"
                    + " COALESCE(p.reference, '')"
                    + " FROM vendor_payment_allocations a"
                    + " JOIN vendor_payments p"
                    + " ON p.vendor_payment_id = a.vendor_payment_id"
                    + " WHERE a.vendor_bill_id = ?"
                    + " ORDER BY p.vendor_payment_id",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("amount", rs.getBigDecimal(1));
                        m.put("paymentId", rs.getLong(2));
                        m.put("paidAt", rs.getString(3));
                        m.put("method", rs.getString(4));
                        m.put("reference", rs.getString(5));
                        return m;
                    }, billId));
            BigDecimal paid = BigDecimal.ZERO;
            for (Map<String, Object> a : (List<Map<String, Object>>) head
                    .get("allocations")) {
                paid = paid.add((BigDecimal) a.get("amount"));
            }
            head.put("paid", paid);
            head.put("balance",
                    Money.nz((BigDecimal) head.get("total")).subtract(paid));
            return head;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP bill get failed", e);
        }
    }

    /** AP payment history grid (newest first). */
    public List<Map<String, Object>> payments(String q, int page,
                                              int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT p.vendor_payment_id, p.vendor_id, v.name,"
                    + " p.amount, p.paid_at, p.payment_method,"
                    + " COALESCE(p.reference, '') FROM vendor_payments p"
                    + " JOIN vendors v ON v.vendor_id = p.vendor_id"
                    + " WHERE p.shop_id = ?"
                    + " AND (v.name LIKE ?"
                    + " OR COALESCE(p.reference, '') LIKE ?"
                    + " OR p.payment_method LIKE ?)"
                    + " ORDER BY p.paid_at DESC, p.vendor_payment_id DESC"
                    + " LIMIT ? OFFSET ?",
                    ApModuleService::mapPaymentRow, shopId(),
                    like, like, like, size,
                    (long) Math.max(0, page) * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP payment list failed", e);
        }
    }

    public long countPayments(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM vendor_payments p"
                    + " JOIN vendors v ON v.vendor_id = p.vendor_id"
                    + " WHERE p.shop_id = ? AND (v.name LIKE ?"
                    + " OR COALESCE(p.reference, '') LIKE ?"
                    + " OR p.payment_method LIKE ?)",
                    rs -> rs.getLong(1), shopId(), like, like, like);
            return n == null ? 0 : n;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP payment count failed", e);
        }
    }

    private static Map<String, Object> mapPaymentRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("vendorId", rs.getLong(2));
        m.put("vendor", rs.getString(3));
        m.put("amount", rs.getBigDecimal(4));
        m.put("paidAt", rs.getString(5));
        m.put("method", rs.getString(6));
        m.put("reference", rs.getString(7));
        return m;
    }

    /** Shared list grid columns for the AP payment history. The
     *  primary key stays a tie breaker only. */
    public static List<ListGrid.Column> paymentColumns() {
        return List.of(
                new ListGrid.Column("vendor", "Vendor", "text", "v.name"),
                new ListGrid.Column("paidAt", "Paid at", "date",
                        "p.paid_at"),
                new ListGrid.Column("method", "Method", "text",
                        "p.payment_method"),
                new ListGrid.Column("reference", "Reference", "text",
                        "COALESCE(p.reference, '')"),
                new ListGrid.Column("amount", "Amount", "number",
                        "p.amount"));
    }

    /** Legacy lists default to a direction the plain ListGrid
     *  fallback (always ascending) cannot express; seed the default
     *  sort into the form when the request carries none. */
    static Map<String, String> defaultSort(Map<String, String> form,
                                           String value) {
        if (form.containsKey("order") || form.containsKey("sort")) {
            return form;
        }
        Map<String, String> seeded = new java.util.LinkedHashMap<>(form);
        seeded.put("order", value);
        return seeded;
    }

    /** One page of AP payments, newest first by default. The q search
     *  and the column filters feed ONE predicate shared by the count
     *  and the row query; sorting applies before LIMIT with the
     *  payment id as the unique tie breaker. Page is 1-based. */
    public ListGrid.Page<Map<String, Object>> paymentsGridPage(
            String q, int page, int size, Map<String, String> form) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = paymentColumns();
        var sort = ListGrid.sort(defaultSort(form, "paidAt:desc"),
                columns, "paidAt");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "p.vendor_payment_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE p.shop_id = ?"
                + " AND (COALESCE(v.name, '') LIKE ? ESCAPE '!'"
                + " OR COALESCE(p.reference, '') LIKE ? ESCAPE '!'"
                + " OR COALESCE(p.payment_method, '') LIKE ?"
                + " ESCAPE '!')" + filters.sql();
        List<Object> args = new ArrayList<>(List.of(shopId(),
                like, like, like));
        args.addAll(filters.args());
        String base = " FROM vendor_payments p"
                + " JOIN vendors v ON v.vendor_id = p.vendor_id"
                + predicate;
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(c,
                    "SELECT p.vendor_payment_id, p.vendor_id, v.name,"
                    + " p.amount, p.paid_at, p.payment_method,"
                    + " COALESCE(p.reference, '')" + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    ApModuleService::mapPaymentRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP payment grid failed", e);
        }
    }

    /**
     * AP-side WO sublet lines (legacy frmAPWO* chain: sublet payables
     * from the AP perspective). Shop-scoped via the parent work order;
     * vendor left-joined — legacy tolerated unresolved/missing vendor
     * refs on sublets.
     */
    public List<Map<String, Object>> sublets(String q, int page,
                                             int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT ws.sublet_id, ws.work_order_id,"
                    + " w.work_order_number, COALESCE(CONCAT('', w.received_at), ''),"
                    + " ws.line_number, COALESCE(v.name, ''),"
                    + " ws.description, ws.cost, ws.sale_price,"
                    + " ws.taxable"
                    + SUBLET_FROM
                    + " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                    + " AND (w.work_order_number LIKE ?"
                    + " OR ws.description LIKE ? OR v.name LIKE ?)"
                    + " ORDER BY ws.sublet_id"
                    + " LIMIT ? OFFSET ?",
                    ApModuleService::mapSubletRow, shopId(),
                    like, like, like, size,
                    (long) Math.max(0, page) * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP sublet list failed", e);
        }
    }

    public long countSublets(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM work_order_sublets ws"
                    + " JOIN work_orders w ON w.work_order_id ="
                    + " ws.work_order_id"
                    + " LEFT JOIN vendors v ON v.vendor_id = ws.vendor_id"
                    + " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                    + " AND (w.work_order_number LIKE ?"
                    + " OR ws.description LIKE ? OR v.name LIKE ?)",
                    rs -> rs.getLong(1), shopId(), like, like, like);
            return n == null ? 0 : n;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP sublet count failed", e);
        }
    }

    private static final String SUBLET_FROM =
            " FROM work_order_sublets ws"
            + " JOIN work_orders w ON w.work_order_id ="
            + " ws.work_order_id"
            + " LEFT JOIN vendors v ON v.vendor_id = ws.vendor_id";

    private static Map<String, Object> mapSubletRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("workOrderId", rs.getLong(2));
        m.put("woNumber", rs.getString(3));
        m.put("received", rs.getString(4));
        m.put("lineNumber", rs.getInt(5));
        m.put("vendor", rs.getString(6));
        m.put("description", rs.getString(7));
        m.put("cost", rs.getBigDecimal(8));
        m.put("salePrice", rs.getBigDecimal(9));
        m.put("taxable", rs.getBoolean(10));
        return m;
    }

    /** Shared list grid columns for the AP sublet lines. The primary
     *  key stays a routing value (WO link) and tie breaker only. */
    public static List<ListGrid.Column> subletColumns() {
        return List.of(
                new ListGrid.Column("woNumber", "WO #", "text",
                        "w.work_order_number"),
                new ListGrid.Column("received", "Received", "date",
                        "w.received_at"),
                new ListGrid.Column("lineNumber", "Line", "number",
                        "ws.line_number"),
                new ListGrid.Column("vendor", "Vendor", "text",
                        "COALESCE(v.name, '')"),
                new ListGrid.Column("description", "Description", "text",
                        "COALESCE(ws.description, '')"),
                new ListGrid.Column("cost", "Cost", "number", "ws.cost"),
                new ListGrid.Column("sale", "Sale", "number",
                        "ws.sale_price"),
                new ListGrid.Column("taxable", "Taxable", "text",
                        "CASE WHEN ws.taxable THEN 'Y' ELSE 'N' END"));
    }

    /** One page of AP sublet lines, shop-scoped via the parent work
     *  order (legacy tolerated unresolved vendor refs — the vendor
     *  stays left-joined). The q search and the column filters feed
     *  ONE predicate shared by the count and the row query; sorting
     *  applies before LIMIT with the sublet id as the tie breaker.
     *  Page is 1-based. */
    public ListGrid.Page<Map<String, Object>> subletsGridPage(
            String q, int page, int size, Map<String, String> form) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = subletColumns();
        var sort = ListGrid.sort(form, columns, "woNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "ws.sublet_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                + " AND (COALESCE(w.work_order_number, '') LIKE ?"
                + " ESCAPE '!' OR COALESCE(ws.description, '') LIKE ?"
                + " ESCAPE '!' OR COALESCE(v.name, '') LIKE ?"
                + " ESCAPE '!')" + filters.sql();
        List<Object> args = new ArrayList<>(List.of(shopId(),
                like, like, like));
        args.addAll(filters.args());
        String base = SUBLET_FROM + predicate;
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(c,
                    "SELECT ws.sublet_id, ws.work_order_id,"
                    + " w.work_order_number, COALESCE(CONCAT('', w.received_at), ''),"
                    + " ws.line_number, COALESCE(v.name, ''),"
                    + " ws.description, ws.cost, ws.sale_price,"
                    + " ws.taxable" + base + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    ApModuleService::mapSubletRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("AP sublet grid failed", e);
        }
    }

    /** Unpaid bills of a vendor with remaining balance (payment form). */
    public List<Map<String, Object>> openBills(long vendorId) {
        vendors.requireExists(vendorId);
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT b.vendor_bill_id,"
                    + " COALESCE(b.vendor_invoice_number, ''),"
                    + " COALESCE(CONCAT('', b.bill_date), ''), COALESCE(CONCAT('', b.due_date), ''),"
                    + " b.total_amount,"
                    + " COALESCE((SELECT SUM(a.amount)"
                    + " FROM vendor_payment_allocations a"
                    + " WHERE a.vendor_bill_id = b.vendor_bill_id), 0)"
                    + " FROM vendor_bills b"
                    + " WHERE b.shop_id = ? AND b.vendor_id = ?"
                    + " AND b.status = 'posted'"
                    + " ORDER BY b.bill_date, b.vendor_bill_id",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        BigDecimal total = rs.getBigDecimal(5);
                        BigDecimal paid = rs.getBigDecimal(6);
                        m.put("id", rs.getLong(1));
                        m.put("invoiceNumber", rs.getString(2));
                        m.put("billDate", rs.getString(3));
                        m.put("dueDate", rs.getString(4));
                        m.put("total", total);
                        m.put("paid", paid);
                        m.put("balance", total.subtract(paid));
                        return m;
                    }, shopId(), vendorId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("open bills failed", e);
        }
    }

    // ---- engine mutations --------------------------------------------

    /** Posts a vendor bill through the engine (double entry, atomic). */
    public BillResult createBill(long vendorId, String invoiceNumber,
                                 LocalDate billDate, LocalDate dueDate,
                                 Long purchaseOrderId,
                                 List<BillLineInput> lineInputs) {
        requireVendor(vendorId);
        if (billDate == null) {
            throw new ErrsException.Validation("bill date required");
        }
        cap(invoiceNumber, 100, "invoice number");
        if (purchaseOrderId != null) {
            requirePo(purchaseOrderId);
        }
        if (lineInputs == null || lineInputs.isEmpty()) {
            throw new ErrsException.Validation(
                    "bill requires at least one line");
        }
        List<BillLine> lines = new ArrayList<>();
        for (BillLineInput l : lineInputs) {
            if (l.partId() != null) {
                requirePart(l.partId());
            }
            String desc = l.description();
            if (desc == null || desc.isBlank()) {
                throw new ErrsException.Validation(
                        "bill line requires a description"
                        + " (or a part that resolves to one)");
            }
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                throw new ErrsException.Validation(
                        "bill line quantity must be > 0");
            }
            // Entry width contract (QA F4): quantity DECIMAL(18,4),
            // unit cost DECIMAL(19,4), description VARCHAR(500) —
            // overflow is a Validation, not a database Invariant.
            cap(desc.trim(), 500, "bill line description");
            BigDecimal qty = Money.fitWidth(l.quantity(), 18, 4,
                    "bill line quantity");
            BigDecimal cost = l.unitCost() == null ? BigDecimal.ZERO
                    : Money.fitWidth(l.unitCost(), 19, 4,
                            "bill line unit cost");
            lines.add(new BillLine(null, l.partId(), desc.trim(),
                    qty, cost));
        }
        return engines.engine().ap().postBill(vendorId, purchaseOrderId,
                invoiceNumber, billDate, dueDate, lines);
    }

    /** Pays vendor bills through the engine (allocations + ceilings). */
    public PaymentResult pay(PaymentInput input) {
        requireVendor(input.vendorId());
        String ref = input.reference() == null
                ? null : input.reference().trim();
        if (ref == null || ref.isEmpty()) {
            throw new ErrsException.Validation(
                    "payment reference required (idempotency key)");
        }
        // Effective width is the derived journal key, not the column:
        // vendor_payments.reference is VARCHAR(150), but the payment
        // journal writes source_reference = "VENDOR-PAYMENT-" + ref
        // into VARCHAR(120) — 15 + 105 = 120 exactly.
        cap(ref, 105, "payment reference");
        String method = input.method() == null
                ? null : input.method().trim();
        if (method == null || method.isEmpty()) {
            throw new ErrsException.Validation("payment method required");
        }
        cap(method, 30, "payment method");
        if (input.paidAt() == null) {
            throw new ErrsException.Validation("payment date required");
        }
        List<AllocationInput> inputs = input.allocations();
        if (inputs == null || inputs.isEmpty()) {
            throw new ErrsException.Validation(
                    "payment requires at least one bill allocation");
        }
        BigDecimal amount = input.amount();
        List<Allocation> allocations = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        Set<Long> seenBills = new HashSet<>();
        for (AllocationInput a : inputs) {
            // PK (vendor_payment_id, vendor_bill_id): the same bill
            // twice in one payment is a caller error. The engine's
            // duplicate catch matches MariaDB error 1062 only; H2
            // reports 23505 and would surface an Invariant 500 where
            // MariaDB answers Validation 400 (SqlErrors canon: accept
            // both stores or the profiles diverge). Reject at entry so
            // both profiles answer the same 400 with the engine's
            // message.
            if (!seenBills.add(a.vendorBillId())) {
                throw new ErrsException.Validation(
                        "bill " + a.vendorBillId()
                        + " already allocated in this payment");
            }
            BigDecimal amt = a.amount();
            if (amt == null) {
                amt = remainingBalance(a.vendorBillId(), input.vendorId());
            }
            // vendor_payment_allocations.amount DECIMAL(19,2).
            amt = Money.fitWidth(amt, 19, 2, "allocation amount");
            sum = sum.add(amt);
            allocations.add(new Allocation(a.vendorBillId(), amt));
        }
        if (amount == null) {
            amount = sum;
        }
        // vendor_payments.amount DECIMAL(19,2).
        amount = Money.fitWidth(amount, 19, 2, "payment amount");
        return engines.engine().ap().payBills(input.vendorId(), amount,
                method, input.paidAt(), ref, allocations);
    }

    /** Derived remaining balance of one bill (default allocation amount). */
    private BigDecimal remainingBalance(long billId, long vendorId) {
        try (Connection c = ds.getConnection()) {
            BigDecimal remaining = EngineDb.querySingle(c,
                    "SELECT b.total_amount - COALESCE((SELECT SUM(a.amount)"
                    + " FROM vendor_payment_allocations a"
                    + " WHERE a.vendor_bill_id = b.vendor_bill_id), 0)"
                    + " FROM vendor_bills b"
                    + " WHERE b.vendor_bill_id = ? AND b.vendor_id = ?"
                    + " AND b.shop_id = ? AND b.status = 'posted'",
                    rs -> rs.getBigDecimal(1), billId, vendorId, shopId());
            if (remaining == null) {
                throw new ErrsException.Validation(
                        "bill " + billId + " is not an open bill of vendor "
                        + vendorId);
            }
            return remaining;
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "bill balance lookup failed", e);
        }
    }

    /** Vendor references in AP payloads (bill head, payment form)
     *  are input, not resources: a dangling reference is invalid
     *  input (400 Validation), unlike the vendor sub-view GETs which
     *  404 (VendorService.requireExists). */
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

    private void requirePo(long poId) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM purchase_orders"
                    + " WHERE purchase_order_id = ? AND shop_id = ?",
                    rs -> rs.getLong(1), poId, shopId());
            if (n == null || n == 0) {
                throw new ErrsException.Validation(
                        "purchase order not found: " + poId);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("PO lookup failed", e);
        }
    }

    private void requirePart(long partId) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM parts WHERE part_id = ?",
                    rs -> rs.getLong(1), partId);
            if (n == null || n == 0) {
                throw new ErrsException.Validation(
                        "part not found: " + partId);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("part lookup failed", e);
        }
    }

    // ---- input assembly helpers (shared by page + API controllers) ----

    /** Form line: partNumber (optional, resolved) or partId, desc, qty, cost. */
    public BillLineInput lineFromForm(Map<String, String> f) {
        Long partId = parseIdOrNull(f.get("partId"), "partId");
        String partNumber = blank(f.get("partNumber"));
        if (partId == null && partNumber != null) {
            partId = resolvePart(partNumber);
        }
        String desc = blank(f.get("description"));
        if (partId != null && desc == null) {
            desc = partDescription(partId);
        }
        BigDecimal qty = f.get("quantity") == null
                || f.get("quantity").isBlank()
                ? null : decimal(f.get("quantity"), "quantity");
        BigDecimal cost = f.get("unitCost") == null
                || f.get("unitCost").isBlank()
                ? null : decimal(f.get("unitCost"), "unitCost");
        return new BillLineInput(partId, desc, qty, cost);
    }

    /** JSON line: same fields, numeric-or-string values. */
    public BillLineInput lineFromJson(Map<String, Object> f) {
        Long partId = f.get("partId") == null ? null
                : toId(f.get("partId"), "partId");
        String partNumber = str(f.get("partNumber"));
        if (partId == null && partNumber != null) {
            partId = resolvePart(partNumber);
        }
        String desc = str(f.get("description"));
        if (partId != null && (desc == null || desc.isBlank())) {
            desc = partDescription(partId);
        }
        return new BillLineInput(partId, desc,
                f.get("quantity") == null ? null
                        : decimal(String.valueOf(f.get("quantity")),
                                "quantity"),
                f.get("unitCost") == null ? null
                        : decimal(String.valueOf(f.get("unitCost")),
                                "unitCost"));
    }

    /** Payment allocation from form fields (billId + optional amount). */
    public AllocationInput allocationFromForm(String billId,
                                              String amount) {
        return new AllocationInput(parseId(billId, "billId"),
                amount == null || amount.isBlank()
                        ? null : decimal(amount, "allocation amount"));
    }

    public AllocationInput allocationFromJson(Map<String, Object> f) {
        if (f.get("vendorBillId") == null) {
            throw new ErrsException.Validation(
                    "allocation requires vendorBillId");
        }
        return new AllocationInput(toId(f.get("vendorBillId"),
                "vendorBillId"),
                f.get("amount") == null ? null
                        : decimal(String.valueOf(f.get("amount")),
                                "allocation amount"));
    }

    /** Date or full datetime string -> LocalDateTime (date = midnight). */
    public LocalDateTime dateTime(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim();
        try {
            if (s.contains("T") || s.contains(" ")) {
                return LocalDateTime.parse(s.replace(' ', 'T'));
            }
            return LocalDate.parse(s).atStartOfDay();
        } catch (DateTimeParseException e) {
            throw new ErrsException.Validation(
                    "invalid date/datetime (expected YYYY-MM-DD): " + v);
        }
    }

    public LocalDate date(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(v.trim());
        } catch (DateTimeParseException e) {
            throw new ErrsException.Validation(
                    "invalid date (expected YYYY-MM-DD): " + v);
        }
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

    private static Long toId(Object v, String field) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        return parseId(str(v), field);
    }

    private static BigDecimal decimal(String v, String field) {
        try {
            return Money.parse(v);
        } catch (ErrsException.Validation e) {
            throw new ErrsException.Validation(field + ": "
                    + e.getMessage());
        }
    }

    /** QA F4 width contract: exactly-at-width is accepted; over-width
     *  is a Validation (MariaDB strict mode would raise Invariant). */
    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    private static String str(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String blank(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
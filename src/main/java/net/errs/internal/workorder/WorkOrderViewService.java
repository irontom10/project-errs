package net.errs.internal.workorder;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.common.web.ListGrid;
import net.errs.engine.ErrsException;
import net.errs.engine.workorder.WoCalculator;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Service;

/** Read-side views for Work Orders / Estimates pages. Mutations go
 *  through the engine (WorkOrderService); this service only reads. */
@Service
public class WorkOrderViewService {

    private final DataSource ds;
    private final net.errs.engine.EngineHolder engines;
    private final net.errs.internal.accounting.PaymentTypesService
            paymentTypes;

    public WorkOrderViewService(
            DataSource ds,
            net.errs.engine.EngineHolder engines,
            net.errs.internal.accounting.PaymentTypesService paymentTypes) {
        this.ds = ds;
        this.engines = engines;
        this.paymentTypes = paymentTypes;
    }

    public record WoRow(long id, String number, String status,
                        String customer, String vehicle, String received,
                        String complaint, BigDecimal total,
                        long customerId, String company, String model) {}

    /** Effective customer name (OpenTickets.CUSTOMER) — company-preferred,
     *  consistent with customerSearch (FIXES-WONEW handoff). */
    private static final String BASE =
            "SELECT w.work_order_id, w.work_order_number, w.status,"
            + " " + OpenTickets.CUSTOMER + ","
            + " COALESCE(a.unit_number, a.vin, ''),"
            + " COALESCE(DATE_FORMAT(w.received_at, '%c/%e/%Y'), ''),"
            + " COALESCE(w.complaint, ''), COALESCE(w.recommendations, ''),"
            + " TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
            + " COALESCE(e.last_name, ''))), w.assigned_employee_id,"
            + " w.customer_id,"
            + " COALESCE(c.company_name, ''), COALESCE(a.model, ''),"
            + " w.asset_id,"
            + " COALESCE(a.engine, ''), COALESCE(a.transmission, ''),"
            + " COALESCE(a.license_plate, ''), COALESCE(a.color, ''),"
            + " COALESCE(a.vin, ''), COALESCE(a.drive_axel, ''),"
            + " COALESCE(a.air_cond, '')"
            + " FROM work_orders w"
            + " JOIN customers c ON c.customer_id = w.customer_id"
            + " LEFT JOIN assets a ON a.asset_id = w.asset_id"
            + " LEFT JOIN employees e"
            + " ON e.employee_id = w.assigned_employee_id"
            + " WHERE w.shop_id = ? AND w.deleted_at IS NULL";

    public record WoPage(List<WoRow> items, long total, int page, int size) {
        public long pages() { return Math.max(1L, (total + size - 1) / size); }
    }

    private static final String SEARCH =
            " AND (? = '' OR w.work_order_number LIKE ?"
            + " OR c.company_name LIKE ? OR c.last_name LIKE ?"
            + " OR c.first_name LIKE ? OR a.unit_number LIKE ? OR a.vin LIKE ?)";

    public List<WoRow> openList(String q, int limit) {
        return openPage(q, 1, limit).items();
    }

    public List<WoRow> closedList(String q, String from, String to,
                                  String paid, int limit) {
        return closedPage(q, from, to, paid, 1, limit).items();
    }

    public WoPage openPage(String q, int page, int size) {
        return listPage(q, " AND w.status IN ('open','in_progress','waiting')",
                "", new Object[0], page, size);
    }

    /** Ticket lists deliberately omit totals: no per-row financial recalculation. */
    public ListGrid.Page<OpenTickets.Row> tickets(String q, String tab, int page, int size,
                                                  Map<String,String> form) {
        boolean counter = "counter".equals(tab);
        var columns=OpenTickets.columns(tab);
        var filters=ListGrid.filters(form,columns);
        var order=ListGrid.orderBy(columns,OpenTickets.sort(form,tab),"w.work_order_id DESC");
        String like="%"+(q==null?"":q.trim())+"%";
        String condition=counter
                ? " AND w.work_order_number LIKE '%OC%' AND w.status IN ('completed','invoiced','closed')"
                  + " AND EXISTS (SELECT 1 FROM invoices i WHERE i.work_order_id=w.work_order_id"
                  + " AND i.shop_id=w.shop_id AND i.status <> 'void'"
                  + " AND i.invoice_id=(SELECT MAX(i2.invoice_id) FROM invoices i2 WHERE i2.work_order_id=w.work_order_id"
                  + " AND i2.shop_id=w.shop_id AND i2.status <> 'void')"
                  + " AND i.total_amount > (SELECT COALESCE(SUM(pa.amount),0) FROM customer_payment_allocations pa WHERE pa.invoice_id=i.invoice_id))"
                : " AND w.work_order_number NOT LIKE '%OC%' AND w.status IN ('open','in_progress','waiting')";
        String from=" FROM work_orders w JOIN customers c ON c.customer_id=w.customer_id"
                + " LEFT JOIN assets a ON a.asset_id=w.asset_id WHERE w.shop_id=? AND w.deleted_at IS NULL"
                + condition + " AND (w.work_order_number LIKE ? OR " + OpenTickets.CUSTOMER + " LIKE ?"
                + " OR " + OpenTickets.VEHICLE + " LIKE ?)" + filters.sql();
        var args=new java.util.ArrayList<Object>(List.of(engines.engine().config().shopId(),like,like,like));
        args.addAll(filters.args());
        int limit=ListGrid.size(size);
        return engines.engine().readTx(conn -> {
            Long n=EngineDb.querySingle(conn,"SELECT COUNT(*)"+from,rs->rs.getLong(1),args.toArray());
            long total=n==null?0:n;
            int actual=ListGrid.page(page,total,limit);
            var params=new java.util.ArrayList<>(args);params.add(limit);params.add((long)(actual-1)*limit);
            var rows=EngineDb.queryList(conn,"SELECT w.work_order_id,w.customer_id,w.work_order_number,"
                    + OpenTickets.CUSTOMER + "," + OpenTickets.COMPANY
                    + ",COALESCE(DATE_FORMAT(w.received_at,'%c/%e/%Y'),''),COALESCE(a.model,''),w.status,"
                    + OpenTickets.VEHICLE + "," + (counter?OpenTickets.PHONE:"''")
                    + ",COALESCE(DATE_FORMAT(w.completed_at,'%c/%e/%Y'),'')"
                    + from + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs->new OpenTickets.Row(rs.getLong(1),rs.getLong(2),rs.getString(3),
                            rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),
                            rs.getString(8),rs.getString(9),rs.getString(10),rs.getString(11)),params.toArray());
            return new ListGrid.Page<>(rows,total,actual,limit);
        });
    }

    public WoPage closedPage(String q, String from, String to,
                             String paid, int page, int size) {
        // frmOCPaidList / frmOCUnPaidList parity: filter closed WOs by
        // the latest invoice's payment balance (allocated >= total ->
        // paid; allocated < total -> unpaid). "" = no filter.
        final String payCond;
        boolean isPaid = "paid".equals(paid);
        boolean isUnpaid = "unpaid".equals(paid);
        if (isPaid || isUnpaid) {
            payCond = " AND EXISTS (SELECT 1 FROM invoices i"
                    + " WHERE i.work_order_id = w.work_order_id"
                    + " AND i.invoice_id = (SELECT MAX(i2.invoice_id)"
                    + " FROM invoices i2 WHERE i2.work_order_id ="
                    + " w.work_order_id)"
                    + " AND (SELECT COALESCE(SUM(a.amount), 0)"
                    + " FROM customer_payment_allocations a"
                    + " WHERE a.invoice_id = i.invoice_id) "
                    + (isPaid ? ">=" : "<") + " i.total_amount)";
        } else {
            payCond = "";
        }
        String first = from == null ? "" : from.trim();
        String last = to == null ? "" : to.trim();
        var bounds = new StringBuilder();
        var dates = new java.util.ArrayList<java.time.LocalDate>();
        java.time.LocalDate fromD = null, toD = null;
        try {
            if (!first.isEmpty()) {
                fromD = java.time.LocalDate.parse(first);
                bounds.append(" AND w.received_at >= ?");
                dates.add(fromD);
            }
            if (!last.isEmpty()) {
                // An exclusive upper bound includes subsecond timestamps on the final day.
                toD = java.time.LocalDate.parse(last);
                bounds.append(" AND w.received_at < ?");
                dates.add(toD.plusDays(1));
            }
        } catch (java.time.DateTimeException e) {
            throw new ErrsException.Validation("Dates must use YYYY-MM-DD");
        }
        Boundary.dateRange(fromD, toD);
        return listPage(q, " AND w.status IN ('completed','invoiced','closed')",
                bounds.toString() + payCond, dates.toArray(), page, size);
    }

    /** Grid columns for the Closed Workorders list. The work order id
     *  stays the link target and tie breaker, never a column. The Total
     *  column mirrors the engine money math (WoCalculator) in trusted
     *  SQL so sorting and filtering agree with the displayed totals. */
    public List<ListGrid.Column> closedColumns() {
        String total = woTotal("w");
        return List.of(
                new ListGrid.Column("number", "WO #", "text",
                        "w.work_order_number"),
                new ListGrid.Column("customer", "Customer", "text",
                        OpenTickets.CUSTOMER),
                new ListGrid.Column("company", "Company", "text",
                        "COALESCE(c.company_name, '')"),
                new ListGrid.Column("received", "Received", "date",
                        "w.received_at"),
                new ListGrid.Column("model", "Model", "text",
                        "COALESCE(a.model, '')"),
                new ListGrid.Column("status", "Status", "text",
                        WoStatusLabels.sqlExpr("w.status")),
                new ListGrid.Column("vehicle", "Vehicle", "text",
                        "COALESCE(a.unit_number, a.vin, '')"),
                new ListGrid.Column("total", "Total", "number", total),
                new ListGrid.Column("complaint", "Complaint", "text",
                        "COALESCE(w.complaint, '')"));
    }

    /** Engine-faithful SQL grand total for work orders alias
     *  {@code a}: per-line HALF-UP rounding, fees/discounts and the
     *  configured tax policy, mirroring WoCalculator.compute. */
    private String woTotal(String a) {
        boolean onNet = engines.engine().config().taxPolicy()
                == WoCalculator.TaxPolicy.ON_NET;
        String labor = "(SELECT COALESCE(SUM(ROUND(COALESCE(wol.estimated_hours, 0)"
                + " * COALESCE(wol.hourly_rate, 0), 2)), 0)"
                + " FROM work_order_labor wol WHERE wol.work_order_id ="
                + " " + a + ".work_order_id)";
        String parts = "(SELECT COALESCE(SUM(ROUND(ROUND(COALESCE(wop.quantity, 0)"
                + " * COALESCE(wop.unit_price, 0), 2)"
                + " + COALESCE(wop.core_charge, 0)"
                + " + COALESCE(wop.hazardous_charge, 0)"
                + " + COALESCE(wop.federal_excise_tax, 0), 2)), 0)"
                + " FROM work_order_parts wop WHERE wop.work_order_id ="
                + " " + a + ".work_order_id)";
        String sublet = "(SELECT COALESCE(SUM(ROUND(wos.sale_price, 2)), 0)"
                + " FROM work_order_sublets wos WHERE wos.work_order_id ="
                + " " + a + ".work_order_id)";
        String fee = "(SELECT COALESCE(SUM(ROUND(woc.amount, 2)), 0)"
                + " FROM work_order_charges woc WHERE"
                + " woc.work_order_id = " + a + ".work_order_id AND"
                + " woc.charge_kind <> 'discount')";
        String discount = "(SELECT COALESCE(SUM(ROUND(woc.amount, 2)), 0)"
                + " FROM work_order_charges woc WHERE"
                + " woc.work_order_id = " + a + ".work_order_id AND"
                + " woc.charge_kind = 'discount')";
        String taxLabor = "(SELECT COALESCE(SUM(CASE WHEN wol.taxable THEN"
                + " ROUND(COALESCE(wol.estimated_hours, 0)"
                + " * COALESCE(wol.hourly_rate, 0), 2) ELSE 0 END), 0)"
                + " FROM work_order_labor wol WHERE wol.work_order_id ="
                + " " + a + ".work_order_id)";
        String taxParts = "(SELECT COALESCE(SUM(CASE WHEN wop.taxable THEN"
                + " ROUND(ROUND(COALESCE(wop.quantity, 0)"
                + " * COALESCE(wop.unit_price, 0), 2)"
                + " + COALESCE(wop.core_charge, 0)"
                + " + COALESCE(wop.hazardous_charge, 0)"
                + " + COALESCE(wop.federal_excise_tax, 0), 2)"
                + " ELSE 0 END), 0)"
                + " FROM work_order_parts wop WHERE wop.work_order_id ="
                + " " + a + ".work_order_id)";
        String taxSublet = "(SELECT COALESCE(SUM(CASE WHEN wos.taxable THEN"
                + " ROUND(wos.sale_price, 2) ELSE 0 END), 0)"
                + " FROM work_order_sublets wos WHERE wos.work_order_id ="
                + " " + a + ".work_order_id)";
        String taxFee = "(SELECT COALESCE(SUM(CASE WHEN woc.taxable THEN"
                + " ROUND(woc.amount, 2) ELSE 0 END), 0)"
                + " FROM work_order_charges woc WHERE"
                + " woc.work_order_id = " + a + ".work_order_id AND"
                + " woc.charge_kind <> 'discount')";
        String grossTaxable = taxLabor + " + " + taxParts + " + "
                + taxSublet + " + " + taxFee;
        String base = onNet
                ? "ROUND(GREATEST(" + grossTaxable + " - " + discount
                        + ", 0), 2)"
                : "ROUND(" + grossTaxable + ", 2)";
        String rate = "CASE WHEN " + a + ".tax_exempt THEN 0 ELSE"
                + " COALESCE(" + a + ".sales_tax_rate, 0) END";
        return "ROUND(" + labor + " + " + parts + " + " + sublet + " + "
                + fee + " - " + discount + " + ROUND(" + base + " * "
                + rate + ", 2), 2)";
    }

    /** Paged closed-WO list: COUNT and rows share ONE predicate (status
     *  set + legacy search + frmOCPaidList paid scope + date bounds +
     *  column filters), sorting applies before LIMIT and
     *  work_order_id DESC is the tie breaker. Displayed totals keep the
     *  engine money math. */
    public ListGrid.Page<WoRow> closedGridPage(int page, int size,
                                               Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = closedColumns();
        var sort = ListGrid.sort(form, columns, "number");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "w.work_order_id DESC");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String like = "%" + query + "%";
        String paid = form.get("paid") == null ? ""
                : form.get("paid").trim();
        // frmOCPaidList / frmOCUnPaidList parity: filter closed WOs by
        // the latest invoice's payment balance.
        final String payCond;
        boolean isPaid = "paid".equals(paid);
        boolean isUnpaid = "unpaid".equals(paid);
        if (isPaid || isUnpaid) {
            payCond = " AND EXISTS (SELECT 1 FROM invoices i"
                    + " WHERE i.work_order_id = w.work_order_id"
                    + " AND i.invoice_id = (SELECT MAX(i2.invoice_id)"
                    + " FROM invoices i2 WHERE i2.work_order_id ="
                    + " w.work_order_id)"
                    + " AND (SELECT COALESCE(SUM(a.amount), 0)"
                    + " FROM customer_payment_allocations a"
                    + " WHERE a.invoice_id = i.invoice_id) "
                    + (isPaid ? ">=" : "<") + " i.total_amount)";
        } else {
            payCond = "";
        }
        String first = form.get("from") == null ? ""
                : form.get("from").trim();
        String last = form.get("to") == null ? "" : form.get("to").trim();
        StringBuilder bounds = new StringBuilder();
        List<java.time.LocalDate> dates = new ArrayList<>();
        java.time.LocalDate fromD = null, toD = null;
        try {
            if (!first.isEmpty()) {
                fromD = java.time.LocalDate.parse(first);
                bounds.append(" AND w.received_at >= ?");
                dates.add(fromD);
            }
            if (!last.isEmpty()) {
                // An exclusive upper bound includes subsecond timestamps
                // on the final day.
                toD = java.time.LocalDate.parse(last);
                bounds.append(" AND w.received_at < ?");
                dates.add(toD.plusDays(1));
            }
        } catch (java.time.DateTimeException e) {
            throw new ErrsException.Validation("Dates must use YYYY-MM-DD");
        }
        Boundary.dateRange(fromD, toD);
        String from = BASE.substring(BASE.indexOf(" FROM work_orders w"));
        String select = BASE.substring(0,
                BASE.indexOf(" FROM work_orders w"));
        String predicate = from
                + " AND w.status IN ('completed','invoiced','closed')"
                + SEARCH + bounds + payCond + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(engines.engine().config().shopId());
        args.add(query);
        java.util.Collections.nCopies(6, like).forEach(args::add);
        args.addAll(dates);
        args.addAll(filters.args());
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)"
                    + predicate, rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<WoRow> rows = EngineDb.queryList(conn,
                    select + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    WorkOrderViewService::mapRow, params.toArray());
            return new ListGrid.Page<>(withTotals(conn, rows), total,
                    actual, limit);
        });
    }

    private WoPage listPage(String q, String status, String extra,
                            Object[] extraArgs, int page, int size) {
        String query = q == null ? "" : q.trim();
        String like = "%" + query + "%";
        int s = Math.max(1, Math.min(500, size));
        String filter = status + SEARCH + extra;
        java.util.ArrayList<Object> args = new java.util.ArrayList<>(
                java.util.List.of(engines.engine().config().shopId(),
                        query, like, like, like, like, like, like));
        java.util.Collections.addAll(args, extraArgs);
        return engines.engine().readTx(conn -> {
            Long count = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + BASE.substring(BASE.indexOf(" FROM work_orders w"))
                    + filter, rs -> rs.getLong(1), args.toArray());
            long total = count == null ? 0 : count;
            int actual = (int) Math.max(1L, Math.min((long) page,
                    Math.max(1L, (total + s - 1) / s)));
            java.util.ArrayList<Object> rowArgs = new java.util.ArrayList<>(args);
            rowArgs.add(s);
            rowArgs.add((long) (actual - 1) * s);
            List<WoRow> rows = EngineDb.queryList(conn,
                    BASE + filter + " ORDER BY w.work_order_id DESC LIMIT ? OFFSET ?",
                    WorkOrderViewService::mapRow, rowArgs.toArray());
            return new WoPage(withTotals(conn, rows), total, actual, s);
        });
    }

    private List<WoRow> withTotals(Connection conn, List<WoRow> rows)
            throws SQLException {
        List<WoRow> out = new java.util.ArrayList<>();
        for (WoRow r : rows) {
            WoCalculator.Totals t = engines.engine().workOrders()
                    .displayTotals(conn, r.id());
            out.add(new WoRow(r.id(), r.number(), r.status(), r.customer(),
                    r.vehicle(), r.received(), r.complaint(),
                    t.grandTotal(), r.customerId(), r.company(),
                    r.model()));
        }
        return out;
    }

    private static WoRow mapRow(java.sql.ResultSet rs) throws SQLException {
        return new WoRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getString(4).trim(), rs.getString(5), rs.getString(6),
                rs.getString(7), null, rs.getLong(11), rs.getString(12),
                rs.getString(13));
    }

    /** Latest invoice + allocated payments + balance (legacy
     *  frmWOClosedBalanceSub: closed-WO balance view). Null when the WO
     *  has no invoice yet. */
    public Map<String, Object> invoiceSummary(long woId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> inv = EngineDb.querySingle(conn,
                    "SELECT i.invoice_id, i.invoice_number, i.status,"
                    + " i.total_amount FROM invoices i"
                    + " WHERE i.work_order_id = ?"
                    + " ORDER BY i.invoice_id DESC LIMIT 1",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("total", rs.getBigDecimal(4));
                        return m;
                    }, woId);
            if (inv == null) {
                return null;
            }
            java.math.BigDecimal allocated = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(a.amount), 0) FROM"
                    + " customer_payment_allocations a"
                    + " WHERE a.invoice_id = ?",
                    rs -> rs.getBigDecimal(1), inv.get("id"));
            inv.put("balance",
                    ((java.math.BigDecimal) inv.get("total"))
                            .subtract(allocated));
            return inv;
        });
    }

    /** Odometer in/out + engine hours in/out + frmWorkordersEdit field
     *  subset for the WO detail (Mileage row + Edit Current Workorder
     *  panel + the routed engine-hours band; fx-wo-complaint-hrs-
     *  routing — legacy tblWorkorders has no hours column, the shop
     *  typed machine readings into the Problem memo and AutosImport
     *  routes bare readings to work_orders.engine_hours_in). */
    public Map<String, Object> odometers(long woId) {
        return engines.engine().readTx(conn -> EngineDb.queryRow(conn,
                "SELECT odometer_in, odometer_out,"
                + " engine_hours_in, engine_hours_out, sales_tax_rate,"
                + " tax_exempt,"
                + " DATE_FORMAT(received_at, '%Y-%m-%d') AS received_at,"
                + " DATE_FORMAT(required_at, '%Y-%m-%d') AS required_at,"
                + " DATE_FORMAT(completed_at, '%Y-%m-%d') AS completed_at,"
                + " purchase_order_reference"
                + " FROM work_orders WHERE work_order_id = ?", woId));
    }

    /** Legacy frmWOClosedPayments: payments allocated against the
     *  WO's invoices (customer_payment_allocations -> invoices). */
    public List<Map<String, Object>> woPayments(long woId) {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT DISTINCT p.customer_payment_id,"
                + " p.payment_method, p.amount, p.received_at,"
                + " COALESCE(p.reference, '') FROM customer_payments p"
                + " JOIN customer_payment_allocations a"
                + " ON a.customer_payment_id = p.customer_payment_id"
                + " JOIN invoices i ON i.invoice_id = a.invoice_id"
                + " WHERE i.work_order_id = ?"
                + " ORDER BY p.customer_payment_id",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("method", rs.getString(2));
                    m.put("amount", rs.getBigDecimal(3));
                    m.put("received", rs.getString(4));
                    m.put("ref", rs.getString(5));
                    return m;
                }, woId));
    }

    public Map<String, Object> detail(long woId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    BASE + " AND w.work_order_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("customer", rs.getString(4).trim());
                        m.put("vehicle", rs.getString(5));
                        m.put("received", rs.getString(6));
                        m.put("complaint", rs.getString(7));
                        m.put("recommendations", rs.getString(8));
                        m.put("assignedEmployee", rs.getString(9));
                        m.put("assignedEmployeeId", rs.getObject(10));
                        m.put("customerId", rs.getLong(11));
                        m.put("company", rs.getString(12));
                        m.put("model", rs.getString(13));
                        m.put("assetId", rs.getObject(14));
                        m.put("engine", rs.getString(15));
                        m.put("transmission", rs.getString(16));
                        m.put("license", rs.getString(17));
                        m.put("color", rs.getString(18));
                        m.put("vin", rs.getString(19));
                        m.put("drv_axle", rs.getString(20));
                        m.put("air_cond", rs.getString(21));
                        return m;
                    }, engines.engine().config().shopId(), woId);
            if (head == null) {
                throw new ErrsException.NotFound(
                        "work order not found: " + woId);
            }
            // The Status panel dates render in the legacy US format
            // (M/D/YYYY) — same shape as the head's Received. The ISO
            // '%Y-%m-%d' strings stay on odometers() for the edit
            // panel's <input type="date"> values (Jesse Dec 17: the
            // panel was mixing "/" and "-").
            head.put("required", EngineDb.querySingle(conn,
                    "SELECT COALESCE(DATE_FORMAT(required_at,"
                    + " '%c/%e/%Y'), '') FROM work_orders"
                    + " WHERE work_order_id = ?",
                    rs -> rs.getString(1), woId));
            head.put("labor", lines(conn,
                    "SELECT line_number, description,"
                    // Billed hours first: the invoice bills estimated_hours
                    // × rate (WoCalculator contract), so Hours×Ext must agree
                    // with it. Legacy lines with actual=0/est>0 (83% of the
                    // corpus) used to show 0 hrs/$0 here while the invoice
                    // billed the estimate (Jesse Dec 17). Fall back to recorded
                    // actual_hours only when there is no estimate.
                    + " COALESCE(estimated_hours, actual_hours), hourly_rate,"
                    + " taxable, employee_id FROM work_order_labor"
                    + " WHERE work_order_id = ? ORDER BY line_number",
                    woId));
            head.put("parts", lines(conn,
                    "SELECT line_number, description, quantity, unit_price,"
                    + " taxable, part_id FROM work_order_parts"
                    + " WHERE work_order_id = ? ORDER BY line_number",
                    woId));
            head.put("sublets", EngineDb.queryList(conn,
                    "SELECT line_number, description, sale_price, cost,"
                    + " taxable, vendor_id FROM work_order_sublets"
                    + " WHERE work_order_id = ? ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("description", rs.getString(2));
                        m.put("salePrice", rs.getBigDecimal(3));
                        m.put("cost", rs.getBigDecimal(4));
                        m.put("taxable", rs.getBoolean(5));
                        m.put("vendorId", rs.getObject(6) == null ? null
                                : rs.getLong(6));
                        return m;
                    }, woId));
            head.put("charges", EngineDb.queryList(conn,
                    "SELECT line_number, description, amount, taxable,"
                    + " charge_kind FROM work_order_charges"
                    + " WHERE work_order_id = ? ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("description", rs.getString(2));
                        m.put("amount", rs.getBigDecimal(3));
                        m.put("taxable", rs.getBoolean(4));
                        m.put("kind", rs.getString(5));
                        return m;
                    }, woId));
            head.put("totals", engines.engine().workOrders()
                    .displayTotals(conn, woId));
            return head;
        });
    }

    /** Check the same shop and deletion scope as the main work order page. */
    public String lineWindowStatus(long woId) {
        return engines.engine().readTx(conn -> {
            String status = EngineDb.querySingle(conn,
                    "SELECT status FROM work_orders WHERE shop_id = ?"
                    + " AND deleted_at IS NULL AND work_order_id = ?",
                    rs -> rs.getString(1), engines.engine().config().shopId(), woId);
            if (status == null) {
                throw new ErrsException.NotFound("work order not found: " + woId);
            }
            return status;
        });
    }

    /** Legacy "Work Order Parts" sub-window (vm/shots/partsblowup.png):
     *  Part # / Part Description / Vendor / Quantity / Hazard /
     *  Core Dep / Cost / Retail / Ext Price. */
    public List<Map<String, Object>> partsWindow(long woId) {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT w.line_number, COALESCE(p.part_number, ''),"
                + " w.description, COALESCE(v.name, ''), w.quantity,"
                + " w.hazardous_charge, w.core_charge, w.unit_cost,"
                + " w.unit_price FROM work_order_parts w"
                + " LEFT JOIN parts p ON p.part_id = w.part_id"
                + " LEFT JOIN vendors v ON v.vendor_id = w.vendor_id"
                + " WHERE w.work_order_id = ?"
                + " ORDER BY w.line_number",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("line", rs.getInt(1));
                    m.put("partNumber", rs.getString(2));
                    m.put("description", rs.getString(3));
                    m.put("vendor", rs.getString(4));
                    m.put("qty", rs.getBigDecimal(5));
                    m.put("hazard", rs.getBigDecimal(6));
                    m.put("coreDep", rs.getBigDecimal(7));
                    m.put("cost", rs.getBigDecimal(8));
                    m.put("price", rs.getBigDecimal(9));
                    return m;
                }, woId));
    }

    /** Legacy "Work Order Labor" sub-window (vm/shots/laborblowup.png):
     *  Labor Type Description / Price / Mechanic / Total / Time. */
    public List<Map<String, Object>> laborWindow(long woId) {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT w.line_number, COALESCE(lc.title, w.description),"
                + " w.hourly_rate,"
                + " COALESCE(TRIM(CONCAT(COALESCE(e.first_name, ''),"
                + " ' ', COALESCE(e.last_name, ''))), ''),"
                + " COALESCE(w.estimated_hours, w.actual_hours)"
                + " FROM work_order_labor w"
                + " LEFT JOIN labor_codes lc"
                + " ON lc.labor_code_id = w.labor_code_id"
                + " LEFT JOIN employees e"
                + " ON e.employee_id = w.employee_id"
                + " WHERE w.work_order_id = ?"
                + " ORDER BY w.line_number",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("line", rs.getInt(1));
                    m.put("title", rs.getString(2));
                    m.put("price", rs.getBigDecimal(3));
                    m.put("mechanic", rs.getString(4));
                    m.put("hours", rs.getBigDecimal(5));
                    return m;
                }, woId));
    }

    private List<Map<String, Object>> lines(Connection conn, String sql,
                                            long woId) {
        try {
            return EngineDb.queryList(conn, sql, rs -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("line", rs.getInt(1));
                m.put("description", rs.getString(2));
                m.put("qty", rs.getBigDecimal(3));
                m.put("price", rs.getBigDecimal(4));
                m.put("taxable", rs.getBoolean(5));
                m.put("refId", rs.getObject(6) == null ? null
                        : rs.getLong(6));
                return m;
            }, woId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("lines failed", e);
        }
    }

    /** Quote data uses the engine's estimated-hours basis, not actual
     * hours from the technician worksheet. All amounts are read-only. */
    public Map<String, Object> quote(long woId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> model = detail(woId);
            model.put("quoteLabor", EngineDb.queryList(conn,
                    "SELECT line_number, description, estimated_hours, hourly_rate"
                    + " FROM work_order_labor WHERE work_order_id = ?"
                    + " ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("description", rs.getString(2));
                        m.put("qty", rs.getBigDecimal(3));
                        m.put("price", rs.getBigDecimal(4));
                        m.put("amount", net.errs.engine.Money.product(
                                rs.getBigDecimal(3), rs.getBigDecimal(4)));
                        return m;
                    }, woId));
            model.put("quoteParts", EngineDb.queryList(conn,
                    "SELECT COALESCE(p.part_number, ''), w.description,"
                    + " w.quantity, w.unit_price, w.core_charge,"
                    + " w.hazardous_charge, w.federal_excise_tax"
                    + " FROM work_order_parts w LEFT JOIN parts p"
                    + " ON p.part_id = w.part_id WHERE w.work_order_id = ?"
                    + " ORDER BY w.line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("partNumber", rs.getString(1));
                        m.put("description", rs.getString(2));
                        m.put("qty", rs.getBigDecimal(3));
                        m.put("price", rs.getBigDecimal(4));
                        var extra = net.errs.engine.Money.sum(rs.getBigDecimal(5),
                                rs.getBigDecimal(6), rs.getBigDecimal(7));
                        m.put("extra", extra);
                        m.put("amount", net.errs.engine.Money.product(
                                rs.getBigDecimal(3), rs.getBigDecimal(4)).add(extra));
                        return m;
                    }, woId));
            return model;
        });
    }

    /** Legacy frmWOProfit / frmWOProfitAll (corpus 33991-34160 +
     *  79800 "Profit For Work Order Number"): the per-WO profit
     *  window. Field formulas mirror the legacy form exactly:
     *  PartProfit = PSell - PCost, LaborProfit = LGross - EmpCost,
     *  WOProfit = PartProfit + LaborProfit, total = PSell + LGross,
     *  and the legacy note "These Totals Do NOT Include Hazard, Core,
     *  or FET Charges" (the fee columns are excluded; feesTotal is
     *  shown separately as shop supplies). Percentages follow the
     *  legacy IIf(denominator=0, 1, num/den) convention.
     *  Honest delta: legacy txtEmpCost (employee pay) has no ERRS
     *  schema home — employees carry no pay rate — so labor cost is 0
     *  and labor profit carries labor retail (the same documented
     *  consolidation as the marketing Profitability Detail report).
     *  Sublet cost has no Totals component; summed here. */
    public Map<String, Object> woProfit(long woId) {
        return engines.engine().readTx(conn -> {
            var t = engines.engine().workOrders().displayTotals(conn, woId);
            BigDecimal subletCost = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(cost), 0) FROM work_order_sublets"
                    + " WHERE work_order_id = ?",
                    rs -> rs.getBigDecimal(1), woId);
            java.math.BigDecimal zero = java.math.BigDecimal.ZERO;
            java.math.BigDecimal one = java.math.BigDecimal.ONE;
            java.math.BigDecimal partsRetail = t.partsTotal();
            java.math.BigDecimal partsCost = t.partsCostTotal();
            java.math.BigDecimal partsProfit = partsRetail.subtract(partsCost);
            java.math.BigDecimal laborRetail = t.laborTotal();
            java.math.BigDecimal laborCost = zero; // no employee pay in schema
            java.math.BigDecimal laborProfit = laborRetail.subtract(laborCost);
            java.math.BigDecimal woProfit = partsProfit.add(laborProfit);
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("partsRetail", partsRetail);
            m.put("partsCost", partsCost);
            m.put("partsProfit", partsProfit);
            m.put("partsProfitPct", pct(partsProfit, partsRetail, one));
            m.put("laborRetail", laborRetail);
            m.put("laborCost", laborCost);
            m.put("laborProfit", laborProfit);
            m.put("laborProfitPct", pct(laborProfit, laborCost, one));
            m.put("woProfit", woProfit);
            m.put("overallPct", pct(woProfit, partsCost.add(laborCost), one));
            m.put("legacyTotal", partsRetail.add(laborRetail));
            m.put("subletRetail", t.subletTotal());
            m.put("subletCost", subletCost == null ? zero : subletCost);
            m.put("shopSupplies", t.feesTotal());
            m.put("discount", t.discountTotal());
            m.put("tax", t.taxAmount());
            m.put("grandTotal", t.grandTotal());
            return m;
        });
    }

    /** Legacy IIf([den]=0, 1, [num]/[den]) percentage convention. */
    private static java.math.BigDecimal pct(java.math.BigDecimal num,
            java.math.BigDecimal den, java.math.BigDecimal fallback) {
        if (den == null || den.signum() == 0) {
            return fallback;
        }
        return num.divide(den, 4, java.math.RoundingMode.HALF_UP);
    }

    /** Legacy frmWOLaborReminders (corpus 33425-33460: Labor Type
     *  combo bound to tblLaborTypes, txtMileage/txtMonths, txtDueFrom/
     *  txtDueTo "Due Between"): the labor-scoped view of the work
     *  order's labor lines. The Labor Type combo filters the line set
     *  by labor code (legacy cboLaborID bound LaborTypeID). Honest
     *  deltas (documented on the page): the legacy per-labor-type
     *  interval schedule tblCRLabor (Days/Miles/AtWith/Run) has 0 rows
     *  in the shop MDB and no ERRS schema counterpart, so no due
     *  computation is rendered; the legacy txtMileage/txtMonths inputs
     *  keyed tblWorkorders.WMiles/WMonths, columns ERRS work_orders
     *  does not carry. */
    public List<Map<String, Object>> woLaborReminders(long woId,
            Long laborCodeId) {
        return engines.engine().readTx(conn -> {
            StringBuilder sql = new StringBuilder(
                    "SELECT l.line_number, l.description,"
                    + " COALESCE(lc.code, ''), COALESCE(lc.title, ''),"
                    + " COALESCE(l.estimated_hours, l.actual_hours),"
                    + " l.hourly_rate, l.completed_at"
                    + " FROM work_order_labor l"
                    + " LEFT JOIN labor_codes lc"
                    + "  ON lc.labor_code_id = l.labor_code_id"
                    + " WHERE l.work_order_id = ?");
            List<Object> args = new ArrayList<>();
            args.add(woId);
            if (laborCodeId != null) {
                sql.append(" AND l.labor_code_id = ?");
                args.add(laborCodeId);
            }
            sql.append(" ORDER BY l.line_number");
            return EngineDb.queryList(conn, sql.toString(), rs -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("lineNumber", rs.getInt(1));
                m.put("description", rs.getString(2));
                m.put("code", rs.getString(3));
                m.put("title", rs.getString(4));
                m.put("hours", rs.getBigDecimal(5));
                m.put("rate", rs.getBigDecimal(6));
                m.put("completedAt", rs.getTimestamp(7));
                return m;
            }, args.toArray());
        });
    }

    /** Labor code list for the legacy Labor Type combo (tblLaborTypes
     *  row source: LaborTypeID + Title). */
    public List<Map<String, Object>> laborCodeOptions() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT labor_code_id, code, title FROM labor_codes"
                + " WHERE active = TRUE ORDER BY title, code",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("title", rs.getString(3));
                    return m;
                }));
    }

    /** Legacy frmWOLaborPrintOrder / frmWOPartsPrintOrder (corpus
     *  33425-33500): per-WO print order grids ("Work Order Print
     *  Order" caption, Print Order button). Legacy selected
     *  POrder + ID + Description ORDER BY POrder; ERRS has no POrder
     *  column — work_order line_number IS the per-WO line order, so
     *  the grids sort by it and the "#" column carries the print
     *  order. Qty (parts) and hours (labor) ride along as the
     *  actionable pick columns of the same lines. */
    public Map<String, Object> printOrders(long woId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("printParts", EngineDb.queryList(conn,
                    "SELECT w.line_number, w.description, w.quantity,"
                    + " COALESCE(p.part_number, '') FROM work_order_parts w"
                    + " LEFT JOIN parts p ON p.part_id = w.part_id"
                    + " WHERE w.work_order_id = ? ORDER BY w.line_number",
                    rs -> {
                        Map<String, Object> x = new java.util.LinkedHashMap<>();
                        x.put("line", rs.getInt(1));
                        x.put("description", rs.getString(2));
                        x.put("qty", rs.getBigDecimal(3));
                        x.put("partNumber", rs.getString(4));
                        return x;
                    }, woId));
            m.put("printLabor", EngineDb.queryList(conn,
                    "SELECT line_number, description,"
                    + " COALESCE(estimated_hours, actual_hours)"
                    + " FROM work_order_labor WHERE work_order_id = ?"
                    + " ORDER BY line_number",
                    rs -> {
                        Map<String, Object> x = new java.util.LinkedHashMap<>();
                        x.put("line", rs.getInt(1));
                        x.put("description", rs.getString(2));
                        x.put("hours", rs.getBigDecimal(3));
                        return x;
                    }, woId));
            return m;
        });
    }

    /** Legacy frmWOEstRevAdd defaults (corpus 32965-33096): the
     *  ApprovedBy box pre-fills from the WO detail contact boxes as
     *  "Last, First", and Phone pre-fills from the customer's phone.
     *  ERRS has no per-WO contact boxes, so the customer's person name
     *  and primary contact phone carry the same defaults. */
    public Map<String, Object> revisionDefaults(long woId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> row = EngineDb.queryRow(conn,
                    "SELECT COALESCE(c.last_name, '') AS last_name,"
                    + " COALESCE(c.first_name, '') AS first_name,"
                    + " COALESCE((SELECT cc.phone FROM customer_contacts"
                    + " cc WHERE cc.customer_id = c.customer_id"
                    + " AND cc.is_primary = 1 ORDER BY cc.contact_id"
                    + " LIMIT 1), '') AS phone"
                    + " FROM work_orders w JOIN customers c"
                    + " ON c.customer_id = w.customer_id"
                    + " WHERE w.work_order_id = ?", woId);
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            if (row == null) {
                return m; // detail() 404s first on unknown WOs
            }
            String last = String.valueOf(row.get("last_name"));
            String first = String.valueOf(row.get("first_name"));
            String name = last.isBlank() ? first
                    : first.isBlank() ? last : last + ", " + first;
            m.put("approvedBy", name);
            m.put("phone", String.valueOf(row.get("phone")));
            return m;
        });
    }

    public Map<String, String> companyPreferences() {
        return engines.engine().readTx(conn ->
                net.errs.internal.system.ShopPreferences.read(conn,
                        engines.engine().config().shopId(), false).values());
    }

    /** Current print identity and presentation settings. These are not
     * historical invoice snapshots and do not alter posted amounts. */
    public Map<String, Object> documentShop() {
        return engines.engine().readTx(conn -> {
            long shopId = engines.engine().config().shopId();
            Map<String, Object> identity = EngineDb.queryRow(conn,
                    "SELECT name, phone, address_line1, address_line2, city,"
                    + " region, postal_code FROM shops WHERE shop_id = ?", shopId);
            if (identity == null) throw new ErrsException.NotFound("shop not found");
            var prefs = net.errs.internal.system.ShopPreferences.read(conn, shopId, true).values();
            identity.put("printHeader", !"false".equals(prefs.get("printHeader")));
            identity.put("printSignature", !"false".equals(prefs.get("printSignature")));
            identity.put("logo", "true".equals(prefs.get("logoEnabled"))
                    ? prefs.getOrDefault("logoData", "") : "");
            identity.put("prefs", prefs);
            return identity;
        });
    }

    /** Invoice + lines for the print view (latest invoice of the WO). */
    public Map<String, Object> invoice(long woId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> inv = EngineDb.querySingle(conn,
                    "SELECT i.invoice_id, i.invoice_number, i.status,"
                    + " i.subtotal, i.tax_amount, i.total_amount,"
                    + " i.issued_on, i.bill_to_name,"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ', COALESCE(c.last_name, '')))"
                    + " FROM invoices i JOIN customers c ON c.customer_id = i.customer_id"
                    + " WHERE i.work_order_id = ? AND i.shop_id = ?"
                    + " ORDER BY i.invoice_id DESC LIMIT 1",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("subtotal", rs.getBigDecimal(4));
                        m.put("tax", rs.getBigDecimal(5));
                        m.put("total", rs.getBigDecimal(6));
                        m.put("issued", rs.getString(7));
                        m.put("billTo", rs.getString(8));
                        m.put("currentCustomer", rs.getString(9));
                        return m;
                    }, woId, engines.engine().config().shopId());
            if (inv == null) {
                throw new ErrsException.State(
                        "work order " + woId + " has no invoice");
            }
            long invoiceId = (Long) inv.get("id");
            inv.put("workOrderId", woId);
            BigDecimal paid = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(amount), 0) FROM customer_payment_allocations"
                    + " WHERE invoice_id = ?", rs -> rs.getBigDecimal(1), invoiceId);
            inv.put("allocated", net.errs.engine.Money.nz(paid));
            inv.put("balance", ((BigDecimal) inv.get("total"))
                    .subtract(net.errs.engine.Money.nz(paid)));
            inv.put("lines", EngineDb.queryList(conn,
                    "SELECT line_number, line_kind, description, quantity,"
                    + " unit_price, line_subtotal, tax_amount, line_total"
                    + " FROM invoice_lines WHERE invoice_id = ?"
                    + " ORDER BY line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("line", rs.getInt(1));
                        m.put("kind", rs.getString(2));
                        m.put("description", rs.getString(3));
                        m.put("qty", rs.getBigDecimal(4));
                        m.put("price", rs.getBigDecimal(5));
                        m.put("subtotal", rs.getBigDecimal(6));
                        m.put("tax", rs.getBigDecimal(7));
                        m.put("total", rs.getBigDecimal(8));
                        return m;
                    }, invoiceId));
            return inv;
        });
    }

    /** Vehicles of a customer with a current ownership link. */
    public List<Map<String, Object>> vehiclesOf(long customerId) {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT a.asset_id, COALESCE(a.unit_number, ''),"
                    + " COALESCE(a.vin, ''), COALESCE(a.manufacturer, ''),"
                    + " COALESCE(a.model, '')"
                    + " , COALESCE(a.license_plate, '') FROM assets a"
                    + " JOIN asset_customer_links l"
                    + " ON l.asset_id = a.asset_id"
                    + " WHERE a.deleted_at IS NULL AND l.customer_id = ?"
                    + " AND (l.valid_until IS NULL OR l.valid_until >"
                    + " CURRENT_DATE) ORDER BY a.asset_id DESC",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("unit", rs.getString(2));
                        m.put("vin", rs.getString(3));
                        m.put("make", rs.getString(4));
                        m.put("model", rs.getString(5));
                        m.put("license", rs.getString(6));
                        return m;
                    }, customerId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicles failed", e);
        }
    }

    /** Invoices posted for a WO (drives reclose sequence). */
    public int invoiceCount(long woId) {
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM invoices WHERE work_order_id = ?",
                    rs -> rs.getLong(1), woId);
            return n == null ? 0 : n.intValue();
        });
    }

    /** Keep numeric work orders and OC counter sales in independent shop sequences. */
    public String nextCounterNumber() {
        return nextTicketNumber(true);
    }

    public String nextWoNumber() {
        return nextTicketNumber(false);
    }

    private String nextTicketNumber(boolean counter) {
        String prefix = counter ? "OC" : "";
        long shopId = engines.engine().config().shopId();
        return engines.engine().readTx(conn -> {
            // frmStartWONumber parity (tblStartingNumbers,
            // kb/03-db-schema-raw.sql:1016): lock the shop's
            // starting-number row so concurrent derivations
            // serialize; uq_work_order_number stays the final
            // guard. The configured start never regresses imported
            // identifiers: the effective next number is
            // max(start_value, MAX(data)+1).
            Long start = EngineDb.querySingle(conn,
                    "SELECT start_value FROM starting_numbers"
                    + " WHERE shop_id = ? AND kind = ? FOR UPDATE",
                    rs -> rs.getLong(1), shopId,
                    counter ? "ocsales" : "workorders");
            var max = EngineDb.querySingle(conn,
                    "SELECT COALESCE(MAX(CAST(SUBSTRING(work_order_number, ?) AS DECIMAL(50,0))), 0)"
                    + " FROM work_orders WHERE shop_id = ? AND UPPER(work_order_number) REGEXP ?",
                    rs -> rs.getBigDecimal(1), prefix.length() + 1,
                    shopId, "^" + prefix + "[0-9]+$");
            java.math.BigDecimal next = max.add(java.math.BigDecimal.ONE);
            if (start != null && java.math.BigDecimal.valueOf(start)
                    .compareTo(next) > 0) {
                next = java.math.BigDecimal.valueOf(start);
            }
            return prefix + next.toPlainString();
        });
    }

    /** Customer/vehicle pickers for the new-WO wizard. */
    public List<Map<String, Object>> customerSearch(String q, int limit) {
        Map<String, String> f = new java.util.LinkedHashMap<>();
        f.put("q", q);
        return customerSearch(f, limit);
    }

    /** Legacy Customer Search dialog fields (vm/shots/custresults.png):
     *  Last Name / Company Name / Phone Number / License Number /
     *  Vin Number / Vehicle Make / Vehicle Model (+ generic q). */
    public List<Map<String, Object>> customerSearch(
            Map<String, String> f, int limit) {
        String like = like(f.get("q"));
        String last = like(f.get("lastName"));
        String company = like(f.get("company"));
        String phone = like(f.get("phone"));
        String license = like(f.get("license"));
        String vin = like(f.get("vin"));
        String make = like(f.get("make"));
        String model = like(f.get("model"));
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    customerSearchSql(),
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("name", rs.getString(2));
                        m.put("company", rs.getString(3));
                        m.put("first", rs.getString(4));
                        m.put("last", rs.getString(5));
                        m.put("phone", rs.getString(6));
                        return m;
                    },
                    like, like, like, like,
                    last, last,
                    company, company,
                    phone, phone,
                    license, license,
                    vin, vin,
                    make, make,
                    model, model,
                    limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "customer search failed: " + e.getMessage(), e);
        }
    }

    /** The production customer-search SELECT behind the legacy
     *  Customer Search results datasheet (THREE columns: Name |
     *  Company Name | Phone Number — vm/shots/custresults.png,
     *  errs-night-vm-city-results-direct.png). The Name column binds
     *  the EFFECTIVE customer name — OpenTickets.CUSTOMER, the
     *  company-preferred expression shared with the WO/estimate list
     *  grids and the AR detail heading (FIXES-ACCT SUSPECTED#1):
     *  company for businesses, first+last for individuals. The raw
     *  company identity binds its own column (blank for person
     *  customers), and the raw name parts stay in the row map: the
     *  estimate and reminder wizards render the legacy two-column
     *  Company/Name datasheet from them. Dialect-neutral:
     *  NULLIF/TRIM/CONCAT/COALESCE/CURRENT_DATE run on MySQL and H2
     *  MODE=MySQL alike (H2GridSqlCompatTest executes this fragment).
     *  Parameter order: q, lastName, company, phone, license, vin,
     *  make, model — each bound twice (emptiness test + LIKE) except
     *  q (emptiness + three LIKE columns) — then the row limit. */
    public static String customerSearchSql() {
        String vehExists =
                " EXISTS (SELECT 1 FROM assets a"
                + " JOIN asset_customer_links l ON l.asset_id = a.asset_id"
                + " WHERE l.customer_id = c.customer_id"
                + " AND a.deleted_at IS NULL"
                + " AND (l.valid_until IS NULL OR l.valid_until >"
                + " CURRENT_DATE) AND ";
        return "SELECT c.customer_id,"
                + OpenTickets.CUSTOMER + ","
                + " COALESCE(c.company_name, ''),"
                + " COALESCE(c.first_name, ''), COALESCE(c.last_name, ''),"
                + " COALESCE((SELECT phone FROM customer_contacts"
                + " WHERE customer_id = c.customer_id"
                + " AND is_primary = TRUE LIMIT 1), '') FROM customers c"
                + " WHERE c.deleted_at IS NULL"
                + " AND (? = '' OR c.company_name LIKE ?"
                + " OR c.last_name LIKE ? OR c.first_name LIKE ?)"
                + " AND (? = '' OR c.last_name LIKE ?)"
                + " AND (? = '' OR c.company_name LIKE ?)"
                + " AND (? = '' OR EXISTS (SELECT 1 FROM customer_contacts p"
                + " WHERE p.customer_id = c.customer_id"
                + " AND p.phone LIKE ?))"
                + " AND (? = '' OR " + vehExists
                + " a.license_plate LIKE ?))"
                + " AND (? = '' OR " + vehExists
                + " a.vin LIKE ?))"
                + " AND (? = '' OR " + vehExists
                + " a.manufacturer LIKE ?))"
                + " AND (? = '' OR " + vehExists
                + " a.model LIKE ?))"
                + " ORDER BY c.customer_id DESC LIMIT ?";
    }

    /** Vehicle Make / Vehicle Model combo sources for the search
     *  dialog (legacy dropdowns). */
    public List<String> assetMakes() {
        return assetDistinct("manufacturer");
    }

    public List<String> assetModels() {
        return assetDistinct("model");
    }

    private List<String> assetDistinct(String column) {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT DISTINCT " + column + " FROM assets"
                    + " WHERE deleted_at IS NULL AND " + column + " <> ''"
                    + " ORDER BY " + column,
                    rs -> rs.getString(1));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("asset distinct failed", e);
        }
    }

    private static String like(String v) {
        // guard pattern: empty string disables the (? = '' OR ...) guard;
        // a non-empty value becomes a LIKE pattern
        String t = v == null ? "" : v.trim();
        return t.isEmpty() ? "" : "%" + t + "%";
    }

    /** Alias cross-reference predicate for the WO part picker — the
     *  proven PartService.list pattern (PARITY-PARTS HANDOFF,
     *  FIXES-WONEW SUSPECTED): a part matches when its number, its
     *  description, or ANY of its part_aliases alternate_numbers
     *  (symmetric tblPartsAlt cross-reference, kb/06
     *  resolve-ANY-known-number rule) matches the query. EXISTS keeps
     *  ONE row per part: no duplicate part rows when several aliases
     *  of the same part match. MySQL and the portable H2 dialect agree
     *  on every construct used here (WorkOrderPartSearchCompatTest). */
    static String partSearchWhere() {
        return " WHERE (? = '' OR p.part_number = ?"
                + " OR p.part_number LIKE CONCAT(?, '%')"
                + " OR p.part_number LIKE CONCAT('%', ?, '%')"
                + " OR p.description LIKE CONCAT('%', ?, '%')"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND (al.alternate_number = ?"
                + " OR al.alternate_number LIKE CONCAT(?, '%')"
                + " OR al.alternate_number LIKE CONCAT('%', ?, '%'))))";
    }

    /** Exact-match precedence (PartService.listRank): exact
     *  number/alias hits rank 0, prefix hits rank 1, NUMBER
     *  substring hits rank 2, description-only hits rank 3; the
     *  part number is the deterministic tie breaker inside a rank.
     *  The contains tier splits number from description so a part
     *  number query never ranks a description hit above a number hit
     *  (Jesse, Dec 17: "part number search is searching via the
     *  description instead of our part number"). */
    static String partSearchRank() {
        return " CASE WHEN p.part_number = ?"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number = ?) THEN 0"
                + " WHEN p.part_number LIKE CONCAT(?, '%')"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number LIKE CONCAT(?, '%')) THEN 1"
                + " WHEN p.part_number LIKE CONCAT('%', ?, '%')"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number LIKE CONCAT('%', ?, '%')) THEN 2"
                + " ELSE 3 END";
    }

    private static String escapeLikePart(String t) {
        return t.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /** WO-side part picker search (Part # box on the WO detail and the
     *  estimate wizard). Resolves part_number / description / alias
     *  with exact-match precedence, one row per part, capped by
     *  {@code limit} (clamped 1..500). */
    public List<Map<String, Object>> partSearch(String q, int limit) {
        String query = q == null ? "" : q.trim();
        String esc = escapeLikePart(query);
        int cap = Math.min(500, Math.max(1, limit));
        String where = partSearchWhere();
        String rank = partSearchRank();
        List<Object> args = new ArrayList<>();
        // WHERE placeholder order: guard, number exact, number prefix,
        // number contains, description contains, alias exact, alias
        // prefix, alias contains.
        args.add(query);
        args.add(query);
        args.add(esc + "%");
        args.add("%" + esc + "%");
        args.add("%" + esc + "%");
        args.add(query);
        args.add(esc + "%");
        args.add("%" + esc + "%");
        // RANK placeholder order: exact tier, prefix tier, contains
        // tier (number/alias substring hits).
        args.add(query);
        args.add(query);
        args.add(esc + "%");
        args.add(esc + "%");
        args.add("%" + esc + "%");
        args.add("%" + esc + "%");
        args.add(cap);
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT p.part_id, p.part_number,"
                    + " COALESCE(p.description, ''), p.stock_item,"
                    + " COALESCE(p.minimum_quantity, 0) FROM parts p"
                    + where
                    + " ORDER BY " + rank + ", p.part_number"
                    + " LIMIT ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("desc", rs.getString(3));
                        m.put("stock", rs.getBoolean(4));
                        m.put("min", rs.getInt(5));
                        return m;
                    }, args.toArray());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("part search failed", e);
        }
    }

    /** Resolve a part number to its id (uq_parts_number: globally unique).
     *  Returns null when the number does not exist. */
    public Long resolvePartId(String partNumber) {
        if (partNumber == null || partNumber.isBlank()) return null;
        try (Connection conn = ds.getConnection()) {
            return EngineDb.querySingle(conn,
                    "SELECT part_id FROM parts WHERE part_number = ?",
                    rs -> rs.getLong(1), partNumber.trim());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("part lookup failed", e);
        }
    }

    /** Legacy frmRecSub opened from frmWODetail (~sq_cfrmWODetail~
     *  sq_cfrmRecSub, objects tsv 1938) is the "Previous
     *  Recommendations" list (corpus 26521: SELECT tblWorkorders
     *  .WorkorderID, tblWorkorders.Recomandation FROM tblWorkorders
     *  WHERE VehicleID = the WO's vehicle). Same vehicle, other work
     *  orders, recommendation note only; most recent first. */
    public List<Map<String, Object>> previousRecommendations(long woId) {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT w.work_order_number,"
                    + " COALESCE(CONCAT('', w.completed_at), ''),"
                    + " COALESCE(w.recommendations, '')"
                    + " FROM work_orders w"
                    + " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                    + " AND w.asset_id IS NOT NULL AND w.asset_id ="
                    + " (SELECT w2.asset_id FROM work_orders w2"
                    + " WHERE w2.work_order_id = ? AND w2.shop_id = ?)"
                    + " AND w.work_order_id <> ?"
                    + " AND COALESCE(w.recommendations, '') <> ''"
                    + " ORDER BY w.work_order_id DESC LIMIT 20",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("number", rs.getString(1));
                        m.put("date", rs.getString(2));
                        m.put("recommendations", rs.getString(3));
                        return m;
                    },
                    engines.engine().config().shopId(), woId,
                    engines.engine().config().shopId(), woId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "previous recommendations failed", e);
        }
    }

    /** Payment terms available at completion (legacy terms list):
     *  the shop-maintained list (PaymentTypesService, legacy
     *  frmPaymentTypes over tblTypeofPayment — round-8 item 4), with
     *  the invoice-derived DISTINCT invoices.payment_terms terms as
     *  the fallback while none is maintained. The row contract
     *  ({code}) and the complete()/reclose() "13" AR gate are
     *  unchanged. */
    public List<Map<String, Object>> terms() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String code : paymentTypes.effective()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", code);
            out.add(m);
        }
        return out;
    }

    /** Employees for technician assignment. */
    public List<Map<String, Object>> employees() {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT employee_id, COALESCE(first_name, ''),"
                    + " COALESCE(last_name, '') FROM employees"
                    + " ORDER BY last_name, first_name",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("name", (rs.getString(2) + " "
                                + rs.getString(3)).trim());
                        return m;
                    });
        } catch (SQLException e) {
            throw new ErrsException.Invariant("employees failed", e);
        }
    }
}
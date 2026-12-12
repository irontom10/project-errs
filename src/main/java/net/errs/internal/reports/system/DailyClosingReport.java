package net.errs.internal.reports.system;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.common.engine.EngineHolder;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Daily Closing report (legacy rptDailyClosing + Old/Shop/ShopOld
 * variants). Mirrors the corpus-decoded frmDailyClosingTotals dialog
 * (kb/07): Between begin/end dates over DateFinished plus the
 * frmWhichOnes option groups — [Work Orders / Counter Sales / Both]
 * and [Closed WO / Reopened WO / Both].
 *
 * <p>Every column is sourced from ERRS tables (work orders, parts,
 * labor, sublets, charges, invoices, payment allocations). Legacy
 * columns with no ERRS schema source (Smog, OilAnt, Discount) are
 * recorded as kb/13 deltas and not rendered.
 */
@Component
public class DailyClosingReport implements ReportFamily {

    private final EngineHolder engines;

    public DailyClosingReport(
            net.errs.internal.reports.ReportService reports) {
        this.engines = reports.engines();
    }

    @Override
    public String reportId() {
        return "daily-closing";
    }

    @Override
    public String reportName() {
        return "Daily Closing";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("wo", "WO"),
                ReportService.Column.date("dateFinished", "Date Finished"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.money("partsTotal", "PartsTotal"),
                ReportService.Column.money("laborTotal", "LaborTotal"),
                ReportService.Column.money("sublet", "Sublet"),
                ReportService.Column.money("coreDep", "CoreDep"),
                ReportService.Column.money("hazard", "Hazard"),
                ReportService.Column.money("tfet", "TFET"),
                ReportService.Column.money("subTotal", "SubTotal"),
                ReportService.Column.money("tax", "Tax"),
                ReportService.Column.money("total", "Total"),
                ReportService.Column.money("paymentAmount", "PaymentAmount"),
                ReportService.Column.number("inProgress", "InProgress"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        LocalDate from = params.from() != null
                ? params.from() : LocalDate.now();
        LocalDate to = params.to() != null ? params.to() : from;
        String mode1 = str(params, "mode1", "both");
        String mode2 = str(params, "mode2", "closed");
        if (!List.of("wo", "counter", "both").contains(mode1)
                || !List.of("closed", "reopened", "both").contains(mode2)
                || from.isAfter(to)) {
            throw new net.errs.engine.ErrsException.Validation("Invalid daily closing criteria");
        }

        StringBuilder sql = new StringBuilder(
                "SELECT w.work_order_number, DATE(w.completed_at),"
                + " COALESCE(NULLIF(c.company_name, ''),"
                + " TRIM(CONCAT(COALESCE(c.first_name, ''), ' ',"
                + " COALESCE(c.last_name, '')))),")
                .append(" COALESCE((SELECT SUM(wp.quantity * wp.unit_price)"
                + " FROM work_order_parts wp WHERE wp.work_order_id ="
                + " w.work_order_id), 0),")
                .append(" COALESCE((SELECT SUM(wl.actual_hours * wl.hourly_rate)"
                + " FROM work_order_labor wl WHERE wl.work_order_id ="
                + " w.work_order_id), 0),")
                .append(" COALESCE((SELECT SUM(ws.sale_price)"
                + " FROM work_order_sublets ws WHERE ws.work_order_id ="
                + " w.work_order_id), 0),")
                .append(" COALESCE((SELECT SUM(wp.core_charge * wp.quantity)"
                + " FROM work_order_parts wp WHERE wp.work_order_id ="
                + " w.work_order_id), 0),")
                .append(" COALESCE((SELECT SUM(wp.hazardous_charge"
                + " * wp.quantity) FROM work_order_parts wp"
                + " WHERE wp.work_order_id = w.work_order_id), 0),")
                .append(" COALESCE((SELECT SUM(wp.federal_excise_tax"
                + " * wp.quantity) FROM work_order_parts wp"
                + " WHERE wp.work_order_id = w.work_order_id), 0),")
                .append(" COALESCE((SELECT SUM(wc.amount)"
                + " FROM work_order_charges wc WHERE wc.work_order_id ="
                + " w.work_order_id), 0),")
                .append(" COALESCE((SELECT inv.tax_amount FROM invoices inv"
                + " WHERE inv.work_order_id = w.work_order_id"
                + " ORDER BY inv.invoice_id DESC LIMIT 1), 0),")
                .append(" COALESCE((SELECT inv.total_amount FROM invoices inv"
                + " WHERE inv.work_order_id = w.work_order_id"
                + " ORDER BY inv.invoice_id DESC LIMIT 1), 0),")
                .append(" COALESCE((SELECT SUM(pa.amount)"
                + " FROM customer_payment_allocations pa JOIN invoices inv"
                + " ON inv.invoice_id = pa.invoice_id"
                + " WHERE inv.work_order_id = w.work_order_id), 0),")
                .append(" CASE WHEN w.status = 'in_progress' THEN 1 ELSE 0 END")
                .append(" FROM work_orders w")
                .append(" JOIN customers c ON c.customer_id ="
                + " w.customer_id")
                .append(" WHERE w.shop_id = ? AND w.deleted_at IS NULL")
                .append(" AND w.completed_at IS NOT NULL")
                .append(" AND DATE(w.completed_at) >= ?")
                .append(" AND DATE(w.completed_at) <= ?");
        List<Object> args = new ArrayList<>();
        args.add(engines.engine().config().shopId());
        args.add(from);
        args.add(to);
        if ("wo".equals(mode1)) {
            sql.append(" AND w.work_order_number NOT LIKE '%OC%'");
        } else if ("counter".equals(mode1)) {
            sql.append(" AND w.work_order_number LIKE '%OC%'");
        }
        if ("closed".equals(mode2)) {
            sql.append(" AND w.status <> 'in_progress'");
        } else if ("reopened".equals(mode2)) {
            sql.append(" AND w.status = 'in_progress'");
        }
        String countSql = "SELECT COUNT(*)"
                + sql.substring(sql.indexOf(" FROM work_orders w"));
        sql.append(" ORDER BY w.completed_at, w.work_order_id LIMIT ? OFFSET ?");
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.size());
        pageArgs.add((long) params.page() * params.size());

        return engines.engine().readTx(conn -> {
        Long totalCount = EngineDb.querySingle(conn, countSql,
                rs -> rs.getLong(1), args.toArray());
        List<Map<String, Object>> rows = EngineDb.queryList(conn,
                        sql.toString(),
                        rs -> {
                            Map<String, Object> row =
                                    new LinkedHashMap<>();
                            row.put("wo", rs.getString(1));
                            row.put("dateFinished",
                                    java.time.LocalDate.parse(rs.getString(2))
                                            .format(java.time.format
                                                    .DateTimeFormatter
                                                    .ofPattern("M/d/yyyy")));
                            row.put("customer", rs.getString(3));
                            BigDecimal parts = rs.getBigDecimal(4);
                            BigDecimal labor = rs.getBigDecimal(5);
                            BigDecimal sublet = rs.getBigDecimal(6);
                            BigDecimal core = rs.getBigDecimal(7);
                            BigDecimal haz = rs.getBigDecimal(8);
                            BigDecimal tfet = rs.getBigDecimal(9);
                            BigDecimal charges = rs.getBigDecimal(10);
                            BigDecimal tax = rs.getBigDecimal(11);
                            BigDecimal invTotal = rs.getBigDecimal(12);
                            BigDecimal pay = rs.getBigDecimal(13);
                            BigDecimal subTotal = parts.add(labor).add(sublet)
                                    .add(charges);
                            row.put("partsTotal", parts);
                            row.put("laborTotal", labor);
                            row.put("sublet", sublet);
                            row.put("coreDep", core);
                            row.put("hazard", haz);
                            row.put("tfet", tfet);
                            row.put("subTotal", subTotal);
                            row.put("tax", tax);
                            row.put("total", invTotal.compareTo(BigDecimal.ZERO)
                                    > 0 ? invTotal : subTotal.add(tax));
                            row.put("paymentAmount", pay);
                            row.put("inProgress", rs.getInt(14));
                            return row;
                        },
                        pageArgs.toArray());

        Map<String, Object> totals = new LinkedHashMap<>();
        String[] sumKeys = {"partsTotal", "laborTotal", "sublet",
                "coreDep", "hazard", "tfet", "subTotal", "tax", "total",
                "paymentAmount"};
        for (String key : sumKeys) {
            BigDecimal acc = BigDecimal.ZERO;
            for (Map<String, Object> row : rows) {
                acc = acc.add((BigDecimal) row.get(key));
            }
            totals.put(key, acc);
        }
        long reopened = 0;
        for (Map<String, Object> row : rows) {
            if ((Integer) row.get("inProgress") == 1) {
                reopened++;
            }
        }
        totals.put("inProgress", reopened);
        return new ReportService.ReportResult(rows, totals, totalCount,
                params.page(), params.size(), Map.of("totalsScope", "page",
                        "effectiveFrom", from.toString(), "effectiveTo", to.toString()));
        });
    }

    private static String str(ReportService.ReportParams params,
                              String key, String dflt) {
        Object v = params.filters().get(key);
        if (v == null || v.toString().isBlank()) {
            return dflt;
        }
        return v.toString();
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptDailyClosing", "rptDailyClosingOld",
                "rptDailyClosingShop", "rptDailyClosingShopOld");
    }
}
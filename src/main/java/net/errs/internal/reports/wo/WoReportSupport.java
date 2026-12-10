package net.errs.internal.reports.wo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.internal.reports.ReportService;

/**
 * Shared machinery for the WO report families (net.errs.internal.reports.wo):
 * shop isolation, whole-day date-range binding, whitelisted equality
 * filters, and dataset-wide monetary totals.
 *
 * <p>Money semantics mirror {@link net.errs.engine.Money} and
 * {@link net.errs.engine.workorder.WoCalculator}: line amounts round
 * HALF_UP to cents exactly once; totals are exact sums of rounded lines.
 * SQL follows the same rule: ROUND(expr, 2) per line, COALESCE/SUM for
 * aggregation, final scale 2 HALF_UP on read.
 *
 * <p>WO status sets used across the family (kb/08 status model):
 * <ul>
 *   <li>active ("open"): open, in_progress, waiting</li>
 *   <li>finished: completed, invoiced, closed</li>
 * </ul>
 */
abstract class WoReportSupport {

    protected final ReportService reports;

    WoReportSupport(ReportService reports) {
        this.reports = reports;
    }

    protected long shopId() {
        return reports.engines().engine().config().shopId();
    }

    /** Inclusive range for DATE columns (" AND col >= ? AND col <= ?"). */
    protected static String dateRange(String col,
            ReportService.ReportParams rp, List<Object> args) {
        StringBuilder sb = new StringBuilder();
        if (rp.from() != null) {
            sb.append(" AND ").append(col).append(" >= ?");
            args.add(java.sql.Date.valueOf(rp.from()));
        }
        if (rp.to() != null) {
            sb.append(" AND ").append(col).append(" <= ?");
            args.add(java.sql.Date.valueOf(rp.to()));
        }
        return sb.toString();
    }

    /** Whole-day inclusive range for DATETIME columns (to + 1 day, exclusive). */
    protected static String dateTimeRange(String col,
            ReportService.ReportParams rp, List<Object> args) {
        StringBuilder sb = new StringBuilder();
        if (rp.from() != null) {
            sb.append(" AND ").append(col).append(" >= ?");
            args.add(java.sql.Date.valueOf(rp.from()));
        }
        if (rp.to() != null) {
            sb.append(" AND ").append(col).append(" < ?");
            args.add(java.sql.Date.valueOf(rp.to().plusDays(1)));
        }
        return sb.toString();
    }

    /** Whitelisted equality filter on an id column; non-numeric values ignored. */
    protected static String filterEqId(String name, String sqlCol,
            ReportService.ReportParams rp, List<Object> args) {
        String v = filterVal(rp, name);
        if (v == null) return "";
        long id;
        try {
            id = Long.parseLong(v);
        } catch (NumberFormatException e) {
            return "";
        }
        args.add(id);
        return " AND " + sqlCol + " = ?";
    }

    /** Whitelisted equality filter on a status/kind column. */
    protected static String filterEq(String name, String sqlCol,
            ReportService.ReportParams rp, List<Object> args) {
        String v = filterVal(rp, name);
        if (v == null) return "";
        args.add(v);
        return " AND " + sqlCol + " = ?";
    }

    /** Filter value or null when absent/blank. */
    protected static String filterVal(ReportService.ReportParams rp,
            String name) {
        Object v = rp.filters().get(name);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    /** Money cell: BigDecimal HALF_UP scale 2, null -> 0.00. */
    protected static BigDecimal money(Object v) {
        if (v == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        if (v instanceof BigDecimal bd) {
            return bd.setScale(2, RoundingMode.HALF_UP);
        }
        return new BigDecimal(v.toString())
                .setScale(2, RoundingMode.HALF_UP);
    }

    // ---- shared SQL fragments for WO-centric families --------------------
    // Table aliases are fixed: w=work_orders, c=customers, a=assets,
    // e=employees (assigned/service writer).

    /** Customer name + vehicle unit number fragments (trailing comma:
     *  always followed by another selected column). */
    protected static String customerVehicle() {
        return """
                TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                    COALESCE(c.first_name, ''), ' ',
                    COALESCE(c.last_name, ''))) AS customer,
                COALESCE(a.unit_number, '') AS vehicle,
                """;
    }

    /**
     * Per-WO labor/parts/sublet amount fragments with WoCalculator line
     * semantics: labor = round2(estimated_hours x hourly_rate); part =
     * round2(quantity x unit_price) + core + hazardous + federal excise;
     * sublet = round2(sale_price). Scalar subqueries => no fan-out.
     */
    protected static String woAmounts() {
        return """
                (SELECT COALESCE(SUM(ROUND(COALESCE(wl.estimated_hours, 0)
                     * wl.hourly_rate, 2)), 0)
                   FROM work_order_labor wl
                  WHERE wl.work_order_id = w.work_order_id) AS laborTotal,
                (SELECT COALESCE(SUM(ROUND(wp.quantity * wp.unit_price, 2)
                     + wp.core_charge + wp.hazardous_charge
                     + wp.federal_excise_tax), 0)
                   FROM work_order_parts wp
                  WHERE wp.work_order_id = w.work_order_id) AS partsTotal,
                (SELECT COALESCE(SUM(ROUND(ws.sale_price, 2)), 0)
                   FROM work_order_sublets ws
                  WHERE ws.work_order_id = w.work_order_id) AS subletTotal
                """;
    }

    /** Standard WO joins (customer required, asset/writer optional). */
    protected static String woJoins() {
        return """
                FROM work_orders w
                JOIN customers c ON c.customer_id = w.customer_id
                LEFT JOIN assets a ON a.asset_id = w.asset_id
                LEFT JOIN employees e ON e.employee_id = w.assigned_employee_id
                """;
    }

    /** Grand-total fragments over a derived table aliased "t" with
     *  laborTotal/partsTotal/subletTotal columns. */
    protected static String woAmountTotals() {
        return "COALESCE(SUM(t.laborTotal), 0) AS laborTotal,"
                + " COALESCE(SUM(t.partsTotal), 0) AS partsTotal,"
                + " COALESCE(SUM(t.subletTotal), 0) AS subletTotal,"
                + " COALESCE(SUM(t.laborTotal + t.partsTotal"
                + " + t.subletTotal), 0) AS grandTotal";
    }

    /**
     * Run the paged query through ReportService (pagination + shop params)
     * and, when totalsQuery is non-null, replace page-only totals with
     * dataset-wide grand totals (the legacy "Totals" report variants).
     * Both queries run inside one read transaction: consistent snapshot.
     *
     * @param totalsQuery single-row SELECT whose column aliases match the
     *                    report column keys of money/number columns
     */
    protected ReportService.ReportResult execute(
            String baseQuery, String countQuery, String totalsQuery,
            List<Object> args, ReportService.ReportParams rp,
            List<ReportService.Column> columns) {
        return reports.engines().engine().readTx(conn -> {
            ReportService.ReportResult page = reports.executeReport(
                    baseQuery, countQuery, args, rp, columns);
            Map<String, Object> totals = page.totals();
            if (totalsQuery != null) {
                Map<String, Object> row = EngineDb.queryRow(conn,
                        totalsQuery, args.toArray());
                Map<String, Object> grand = new LinkedHashMap<>();
                if (row != null) {
                    for (ReportService.Column col : columns) {
                        if (col.showInTotal()) {
                            grand.put(col.key(), money(row.get(col.key())));
                        }
                    }
                }
                totals = grand;
            }
            return new ReportService.ReportResult(page.rows(), totals,
                    page.totalCount(), page.page(), page.size(),
                    page.metadata());
        });
    }

    /** Pass the shop template variant through to the result metadata. */
    protected static ReportService.ReportResult withTemplate(
            ReportService.ReportResult r, ReportService.ReportParams rp) {
        String template = filterVal(rp, "template");
        if (template == null) return r;
        Map<String, Object> md = new LinkedHashMap<>(r.metadata());
        md.put("template", template);
        return new ReportService.ReportResult(r.rows(), r.totals(),
                r.totalCount(), r.page(), r.size(), md);
    }
}

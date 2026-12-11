package net.errs.internal.reports.marketing;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Profitability Detail report: legacy rptProfitDetail and its
 * consolidated alt variant rptProfitDetailAlt (report matrix rows
 * rptProfitDetail/rptProfitDetailAlt, Marketing).
 *
 * <p>Completed work orders of the running shop (wo.completed_at in
 * range): revenue vs cost vs margin per work order, with the customer.
 * Parts revenue is quantity x unit_price and parts cost is quantity x
 * line unit_cost (work_order_parts carries per-line cost); labor
 * revenue is hours x hourly_rate and the schema has NO per-line labor
 * cost, so labor cost/margin carry revenue only (same documented
 * consolidation semantics as the PL groups family).
 *
 * <p>scope filter: {@code all} (default; parts + labor, legacy
 * rptProfitDetail) or {@code parts} (parts lines only, no labor join —
 * reproduces the alt variant's table set per the matrix: work_orders +
 * work_order_parts, legacy rptProfitDetailAlt). customer filter:
 * numeric id or name search. Invalid scope raises Validation (400).
 */
@Component
public class ProfitDetailReport implements ReportFamily {

    private final ReportService reports;

    public ProfitDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "profit-detail";
    }

    @Override
    public String reportName() {
        return "Profitability Detail";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "Work Order"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.date("completedOn", "Completed"),
                ReportService.Column.money("partsRevenue", "Parts Revenue"),
                ReportService.Column.money("partsCost", "Parts Cost"),
                ReportService.Column.money("laborRevenue", "Labor Revenue"),
                ReportService.Column.money("totalRevenue", "Total Revenue"),
                ReportService.Column.money("totalCost", "Total Cost"),
                ReportService.Column.money("margin", "Margin"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String scope = MktSql.enumFilter(params.filters().get("scope"),
                "all", "all", "parts");
        Object customer = params.filters().get("customer");
        boolean withLabor = "all".equals(scope);
        // Labor revenue expression (empty join in parts-only scope).
        String laborExpr = withLabor
                ? " + COALESCE(lr.laborRevenue, 0)" : "";

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(
                " WHERE wo.shop_id = ? AND wo.completed_at IS NOT NULL");
        where.append(MktSql.dateClause("wo.completed_at",
                params.from(), params.to(), args));
        where.append(MktSql.customerFilter("c", customer, args));

        String laborJoin = withLabor
                ? " LEFT JOIN (SELECT wl.work_order_id AS woId,"
                + " COALESCE(SUM(COALESCE(wl.actual_hours,"
                + " wl.estimated_hours, 0) * wl.hourly_rate), 0)"
                + " AS laborRevenue"
                + " FROM work_order_labor wl"
                + " GROUP BY wl.work_order_id) lr"
                + " ON lr.woId = wo.work_order_id"
                : "";

        String baseQuery = "SELECT wo.work_order_number AS woNumber, "
                + MktSql.customerNameExpr("c") + " AS customerName, "
                + "DATE(wo.completed_at) AS completedOn, "
                + "pr.partsRevenue AS partsRevenue, "
                + "pr.partsCost AS partsCost, "
                + (withLabor ? "COALESCE(lr.laborRevenue, 0)" : "0")
                + " AS laborRevenue, "
                + "pr.partsRevenue" + laborExpr
                + " AS totalRevenue, "
                + "pr.partsCost AS totalCost, "
                + "pr.partsRevenue" + laborExpr
                + " - pr.partsCost AS margin "
                + "FROM work_orders wo "
                + "JOIN customers c ON c.customer_id = wo.customer_id "
                + "JOIN (SELECT wp.work_order_id AS woId, "
                + "COALESCE(SUM(wp.quantity * wp.unit_price), 0)"
                + " AS partsRevenue, "
                + "COALESCE(SUM(wp.quantity * COALESCE(wp.unit_cost, 0)),"
                + " 0) AS partsCost "
                + "FROM work_order_parts wp "
                + "GROUP BY wp.work_order_id) pr "
                + "ON pr.woId = wo.work_order_id "
                + laborJoin
                + where
                + " ORDER BY wo.completed_at, wo.work_order_id";

        return reports.executeReport(baseQuery, MktSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptProfitDetail", "rptProfitDetailAlt");
    }
}
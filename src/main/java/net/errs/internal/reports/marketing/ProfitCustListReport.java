package net.errs.internal.reports.marketing;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Profit customer list report: legacy rptProfitComCustomerList and
 * rptProfitLCustomerList (report matrix rows, Marketing; Profit
 * Producer campaign audiences).
 *
 * <p>Customers of the running shop with at least one completed work
 * order in the date range, with their completed-WO profit figures
 * (work order count, parts+labor revenue, parts cost, margin).
 * customers is a global table (no shop_id — verified against
 * errs_db_2); shop isolation comes from the shop-scoped work_order
 * aggregations every row must join through.
 *
 * <p>segment filter (consolidation of the Com/L variants): {@code all}
 * (default), {@code com} = commercial audience (customer_kind
 * 'business', per the matrix "commercial list variant"), {@code labor}
 * = customers with completed-WO labor revenue. The legacy "L" variant
 * semantics are not recoverable from the legacy corpus/matrix beyond
 * "L variant"; labor-revenue targeting is the documented mapping.
 * Invalid segment raises Validation (400).
 */
@Component
public class ProfitCustListReport implements ReportFamily {

    private final ReportService reports;

    public ProfitCustListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "profit-cust-list";
    }

    @Override
    public String reportName() {
        return "Profit Customer List";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "Customer ID"),
                ReportService.Column.text("customerName", "Customer Name"),
                ReportService.Column.text("customerKind", "Kind"),
                ReportService.Column.number("woCount", "Work Orders"),
                ReportService.Column.money("revenue", "Revenue"),
                ReportService.Column.money("cost", "Cost"),
                ReportService.Column.money("margin", "Margin"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String segment = MktSql.enumFilter(params.filters().get("segment"),
                "all", "all", "com", "labor");

        // Three shop-scoped derived aggregations, each consuming the
        // shop id plus its date parameters in textual order.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        String woWhere = shopDateWhere(params, args);
        args.add(shopId);
        String ppWhere = shopDateWhere(params, args);
        args.add(shopId);
        String llWhere = shopDateWhere(params, args);

        String extra = "";
        if ("com".equals(segment)) {
            extra = " AND c.customer_kind = 'business'";
        } else if ("labor".equals(segment)) {
            extra = " AND COALESCE(ll.laborRevenue, 0) > 0";
        }

        String baseQuery = """
                SELECT c.customer_id AS customerId,
                """ + MktSql.customerNameExpr("c") + """
                 AS customerName,
                c.customer_kind AS customerKind,
                w.woCount AS woCount,
                COALESCE(pp.partsRevenue, 0)
                    + COALESCE(ll.laborRevenue, 0) AS revenue,
                COALESCE(pp.partsCost, 0) AS cost,
                COALESCE(pp.partsRevenue, 0)
                    + COALESCE(ll.laborRevenue, 0)
                    - COALESCE(pp.partsCost, 0) AS margin
                FROM customers c
                JOIN (SELECT wo.customer_id AS cid, COUNT(*) AS woCount
                      FROM work_orders wo""" + woWhere + "\n" + """
                      GROUP BY wo.customer_id) w
                  ON w.cid = c.customer_id
                LEFT JOIN (SELECT wo.customer_id AS cid,
                                  COALESCE(SUM(wp.quantity
                                      * wp.unit_price), 0) AS partsRevenue,
                                  COALESCE(SUM(wp.quantity
                                      * COALESCE(wp.unit_cost, 0)), 0)
                                      AS partsCost
                           FROM work_order_parts wp
                           JOIN work_orders wo
                             ON wo.work_order_id = wp.work_order_id"""
                + ppWhere + "\n" + """
                           GROUP BY wo.customer_id) pp
                  ON pp.cid = c.customer_id
                LEFT JOIN (SELECT wo.customer_id AS cid,
                                  COALESCE(SUM(COALESCE(wl.actual_hours,
                                      wl.estimated_hours, 0)
                                      * wl.hourly_rate), 0) AS laborRevenue
                           FROM work_order_labor wl
                           JOIN work_orders wo
                             ON wo.work_order_id = wl.work_order_id"""
                + llWhere + "\n" + """
                           GROUP BY wo.customer_id) ll
                  ON ll.cid = c.customer_id
                WHERE c.deleted_at IS NULL""" + extra + """
                
                ORDER BY customerName
                """;

        return reports.executeReport(baseQuery, MktSql.countOf(baseQuery),
                args, params, columns());
    }

    /**
     * Append the shop-scoped completed-WO predicate (and date params)
     * for one derived aggregation; the shop id parameter must already
     * be in {@code args} before the call (textual order).
     */
    private String shopDateWhere(
            ReportService.ReportParams params, List<Object> args) {
        return " WHERE wo.shop_id = ? AND wo.completed_at IS NOT NULL"
                + MktSql.dateClause("wo.completed_at",
                        params.from(), params.to(), args);
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptProfitComCustomerList", "rptProfitLCustomerList");
    }
}
package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Custom labor subtotals: legacy rptLaborSubCustom with the totals
 * variant (rptLaborSubCustomTotal) consolidated — one row per labor
 * code with line count, total hours and billed amount from
 * work_order_labor (custom = shop-defined labor codes, legacy
 * tblLaborTypes).
 *
 * <p>Filters: {@code code} (labor code prefix), {@code from}/{@code to}
 * (WO created date, inclusive).
 */
@Component
public class LaborCustomSubReport implements ReportFamily {

    private final ReportService reports;

    public LaborCustomSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "labor-custom-sub";
    }

    @Override
    public String reportName() {
        return "Custom Labor Subtotals";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("code", "Code"),
                ReportService.Column.text("title", "Title"),
                ReportService.Column.number("lineCount", "Lines"),
                ReportService.Column.number("totalHours", "Total Hours"),
                ReportService.Column.money("totalAmount", "Total Amount")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        StringBuilder usageWhere = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                + " AND wl.labor_code_id IS NOT NULL");
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        LaborFilters.dateClause(usageWhere, args, "w.created_at",
                params.from(), params.to());

        String usageSub = " (SELECT wl.labor_code_id AS code_id,"
                + " COUNT(*) AS line_count,"
                + " SUM(COALESCE(wl.estimated_hours, 0)) AS total_hours,"
                + " SUM(ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * wl.hourly_rate, 2)) AS total_amount"
                + " FROM work_order_labor wl"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wl.work_order_id"
                + usageWhere
                + " GROUP BY wl.labor_code_id) u";

        String code = LaborFilters.str(params.filters(), "code");
        StringBuilder codeWhere = new StringBuilder();
        List<Object> codeArgs = new ArrayList<>();
        if (code != null) {
            codeWhere.append(" WHERE lc.code LIKE CONCAT(?, '%')");
            codeArgs.add(code);
        }

        String baseQuery = "SELECT lc.code AS code, lc.title AS title,"
                + " COALESCE(u.line_count, 0) AS lineCount,"
                + " COALESCE(u.total_hours, 0) AS totalHours,"
                + " COALESCE(u.total_amount, 0) AS totalAmount"
                + " FROM labor_codes lc"
                + " LEFT JOIN" + usageSub
                + " ON u.code_id = lc.labor_code_id"
                + codeWhere
                + " ORDER BY lc.code";

        // Count keeps the same LEFT JOIN structure so both queries bind
        // identical parameter sequences (the grouped subquery is 1:1 on
        // code_id and cannot change the labor-code row count).
        String countQuery = "SELECT COUNT(*) FROM labor_codes lc"
                + " LEFT JOIN" + usageSub
                + " ON u.code_id = lc.labor_code_id"
                + codeWhere;

        List<Object> allArgs = new ArrayList<>(args);
        allArgs.addAll(codeArgs);

        return reports.executeReport(baseQuery, countQuery, allArgs,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptLaborSubCustom", "rptLaborSubCustomTotal");
    }
}

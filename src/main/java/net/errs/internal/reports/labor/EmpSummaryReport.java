package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Employee summary: legacy rptEmpSummary with the summary-sub
 * (rptEmpSummarySub) variant consolidated — one row per employee with
 * labor line count, distinct WOs touched, total hours and billed
 * labor (per-line round_half_up, as posted by the engine).
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (WO created date, inclusive).
 */
@Component
public class EmpSummaryReport implements ReportFamily {

    private final ReportService reports;

    public EmpSummaryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "emp-summary";
    }

    @Override
    public String reportName() {
        return "Employee Summary";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("employee", "Employee"),
                ReportService.Column.number("laborLines", "Labor Lines"),
                ReportService.Column.number("woCount", "WOs"),
                ReportService.Column.number("totalHours", "Total Hours"),
                ReportService.Column.money("laborBilled", "Labor Billed")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        StringBuilder laborWhere = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                + " AND wl.employee_id IS NOT NULL");
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        LaborFilters.dateClause(laborWhere, args, "w.created_at",
                params.from(), params.to());

        String laborSub = " (SELECT wl.employee_id AS emp_id,"
                + " COUNT(*) AS labor_lines,"
                + " COUNT(DISTINCT wl.work_order_id) AS wo_count,"
                + " SUM(COALESCE(wl.estimated_hours, 0)) AS total_hours,"
                + " SUM(ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * wl.hourly_rate, 2)) AS labor_billed"
                + " FROM work_order_labor wl"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wl.work_order_id"
                + laborWhere
                + " GROUP BY wl.employee_id) s";

        Long employee = LaborFilters.num(params.filters(), "employee");
        String outerWhere = employee == null ? "" : " WHERE e.employee_id = ?";
        if (employee != null) {
            args.add(employee);
        }

        String baseQuery = "SELECT " + LaborFilters.EMPLOYEE_NAME
                + " AS employee,"
                + " COALESCE(s.labor_lines, 0) AS laborLines,"
                + " COALESCE(s.wo_count, 0) AS woCount,"
                + " COALESCE(s.total_hours, 0) AS totalHours,"
                + " COALESCE(s.labor_billed, 0) AS laborBilled"
                + " FROM employees e"
                + " LEFT JOIN" + laborSub
                + " ON s.emp_id = e.employee_id"
                + outerWhere
                + " ORDER BY employee";

        // Count keeps the same LEFT JOIN structure so both queries bind
        // identical parameter sequences (the grouped subquery is 1:1 on
        // emp_id and cannot change the employee row count).
        String countQuery = "SELECT COUNT(*) FROM employees e"
                + " LEFT JOIN" + laborSub
                + " ON s.emp_id = e.employee_id"
                + outerWhere;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptEmpSummary", "rptEmpSummarySub");
    }
}

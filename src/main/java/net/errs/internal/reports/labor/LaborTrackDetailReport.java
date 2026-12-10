package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Labor tracking detail: legacy rptLaborTrackDet. One row per
 * work_order_labor line with estimated vs actual hours, rate, billed
 * amount and completion timestamp — the tracking view legacy used to
 * compare booked vs worked time.
 *
 * <p>Filters: {@code employee} (employee id), {@code laborCode}
 * (exact labor code), {@code from}/{@code to} (WO created date,
 * inclusive).
 */
@Component
public class LaborTrackDetailReport implements ReportFamily {

    private final ReportService reports;

    public LaborTrackDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "labor-track-detail";
    }

    @Override
    public String reportName() {
        return "Labor Tracking Detail";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("employee", "Employee"),
                ReportService.Column.text("laborCode", "Labor Code"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.number("estimatedHours", "Est Hours"),
                ReportService.Column.number("actualHours", "Actual Hours"),
                ReportService.Column.money("hourlyRate", "Hourly Rate"),
                ReportService.Column.money("billedAmount", "Billed"),
                ReportService.Column.text("completedAt", "Completed")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        StringBuilder where = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        Long employee = LaborFilters.num(params.filters(), "employee");
        if (employee != null) {
            where.append(" AND wl.employee_id = ?");
            args.add(employee);
        }
        String laborCode = LaborFilters.str(params.filters(), "laborCode");
        if (laborCode != null) {
            where.append(" AND lc.code = ?");
            args.add(laborCode);
        }
        LaborFilters.dateClause(where, args, "w.created_at",
                params.from(), params.to());

        String baseQuery = "SELECT w.work_order_number AS woNumber,"
                + " " + LaborFilters.EMPLOYEE_NAME + " AS employee,"
                + " COALESCE(lc.code, '') AS laborCode,"
                + " COALESCE(wl.description, '') AS description,"
                + " COALESCE(wl.estimated_hours, 0) AS estimatedHours,"
                + " COALESCE(wl.actual_hours, 0) AS actualHours,"
                + " wl.hourly_rate AS hourlyRate,"
                + " ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * wl.hourly_rate, 2) AS billedAmount,"
                + " wl.completed_at AS completedAt"
                + " FROM work_order_labor wl"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wl.work_order_id"
                + " LEFT JOIN employees e ON e.employee_id ="
                + " wl.employee_id"
                + " LEFT JOIN labor_codes lc ON lc.labor_code_id ="
                + " wl.labor_code_id"
                + where
                + " ORDER BY w.work_order_number, wl.line_number";

        String countQuery = "SELECT COUNT(*)"
                + " FROM work_order_labor wl"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wl.work_order_id"
                + " LEFT JOIN labor_codes lc ON lc.labor_code_id ="
                + " wl.labor_code_id"
                + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptLaborTrackDet");
    }
}

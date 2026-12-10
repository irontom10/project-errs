package net.errs.internal.reports.labor;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Work for the day: legacy rptWorkForTheDay with the labor variant
 * (rptWorkForDayLabor) consolidated — the labor entries performed on a
 * given day (defaults to today, as legacy), one row per time entry
 * with mechanic, WO, kind, start/end and duration.
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (entry start date, inclusive; defaults to today when absent).
 */
@Component
public class WorkForDayReport implements ReportFamily {

    private final ReportService reports;

    public WorkForDayReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "work-for-day";
    }

    @Override
    public String reportName() {
        return "Work For The Day";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("employee", "Mechanic"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("entryKind", "Kind"),
                ReportService.Column.text("startedAt", "Started"),
                ReportService.Column.text("endedAt", "Ended"),
                ReportService.Column.number("minutes", "Minutes")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        // Legacy default: no dates given -> today.
        LocalDate from = params.from() != null
                ? params.from() : LocalDate.now();
        LocalDate to = params.to() != null ? params.to() : from;

        StringBuilder where = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        Long employee = LaborFilters.num(params.filters(), "employee");
        if (employee != null) {
            where.append(" AND t.employee_id = ?");
            args.add(employee);
        }
        LaborFilters.dateClause(where, args, "t.started_at", from, to);

        String baseQuery = "SELECT " + LaborFilters.EMPLOYEE_NAME
                + " AS employee,"
                + " w.work_order_number AS woNumber,"
                + " t.entry_kind AS entryKind,"
                + " t.started_at AS startedAt,"
                + " t.ended_at AS endedAt,"
                + " TIMESTAMPDIFF(MINUTE, t.started_at,"
                + " COALESCE(t.ended_at, t.started_at)) AS minutes"
                + " FROM time_entries t"
                + " JOIN employees e ON e.employee_id = t.employee_id"
                + " JOIN work_orders w ON w.work_order_id ="
                + " t.work_order_id"
                + where
                + " ORDER BY t.started_at";

        String countQuery = "SELECT COUNT(*)"
                + " FROM time_entries t"
                + " JOIN employees e ON e.employee_id = t.employee_id"
                + " JOIN work_orders w ON w.work_order_id ="
                + " t.work_order_id"
                + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptWorkForTheDay", "rptWorkForDayLabor");
    }
}

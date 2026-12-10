package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Rennsport mechanic worksheet: legacy rptRennMechWorkSheet with the
 * labor-only (rptRennMechLabor) and parts (rptRennMechParts) variants
 * consolidated — Rennsport is a shop-template alias of the mechanic
 * worksheet, aggregated per mechanic x day (WO count, hours, entries).
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (entry start date, inclusive).
 */
@Component
public class RennWorksheetReport implements ReportFamily {

    private final ReportService reports;

    public RennWorksheetReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "renn-worksheet";
    }

    @Override
    public String reportName() {
        return "Rennsport Mechanic Worksheet";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("employee", "Mechanic"),
                ReportService.Column.date("workDate", "Work Date"),
                ReportService.Column.number("woCount", "WOs"),
                ReportService.Column.number("hours", "Hours"),
                ReportService.Column.number("entries", "Entries")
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
            where.append(" AND t.employee_id = ?");
            args.add(employee);
        }
        LaborFilters.dateClause(where, args, "t.started_at",
                params.from(), params.to());

        String baseQuery = "SELECT " + LaborFilters.EMPLOYEE_NAME
                + " AS employee,"
                + " DATE(t.started_at) AS workDate,"
                + " COUNT(DISTINCT t.work_order_id) AS woCount,"
                + " ROUND(SUM(TIMESTAMPDIFF(MINUTE, t.started_at,"
                + " COALESCE(t.ended_at, t.started_at))) / 60, 2)"
                + " AS hours,"
                + " COUNT(*) AS entries"
                + " FROM time_entries t"
                + " JOIN employees e ON e.employee_id = t.employee_id"
                + " JOIN work_orders w ON w.work_order_id ="
                + " t.work_order_id"
                + where
                + " GROUP BY e.employee_id, e.first_name, e.last_name,"
                + " DATE(t.started_at)"
                + " ORDER BY workDate DESC, employee";

        String countQuery = "SELECT COUNT(*) FROM ("
                + " SELECT t.time_entry_id"
                + " FROM time_entries t"
                + " JOIN employees e ON e.employee_id = t.employee_id"
                + " JOIN work_orders w ON w.work_order_id ="
                + " t.work_order_id"
                + where
                + " GROUP BY t.employee_id, DATE(t.started_at)"
                + ") g";

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptRennMechWorkSheet", "rptRennMechLabor",
                "rptRennMechParts");
    }
}

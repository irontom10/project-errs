package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Employee punches (time clock): legacy rptEmployeePunches with the
 * all-employees (rptEmpPunchesAll) and per-employee (rptEmpPunchesEmp)
 * variants consolidated — one row per time entry with start/end,
 * duration in minutes and the related WO.
 *
 * <p>Shop note: time_entries carry no shop_id (schema); WO-linked
 * entries are shop-isolated through work_orders. The {@code employee}
 * filter selects the per-employee (Emp) variant.
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (entry start date, inclusive).
 */
@Component
public class EmpPunchesReport implements ReportFamily {

    private final ReportService reports;

    public EmpPunchesReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "emp-punches";
    }

    @Override
    public String reportName() {
        return "Employee Punches";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("employee", "Employee"),
                ReportService.Column.text("entryKind", "Kind"),
                ReportService.Column.text("startedAt", "Started"),
                ReportService.Column.text("endedAt", "Ended"),
                ReportService.Column.number("minutes", "Minutes"),
                ReportService.Column.text("woNumber", "WO #")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        Long employee = LaborFilters.num(params.filters(), "employee");
        if (employee != null) {
            where.append(" AND t.employee_id = ?");
            args.add(employee);
        }
        where.append(" AND (t.work_order_id IS NULL OR"
                + " (w.shop_id = ? AND w.deleted_at IS NULL))");
        args.add(reports.engines().engine().config().shopId());
        LaborFilters.dateClause(where, args, "t.started_at",
                params.from(), params.to());

        String baseQuery = "SELECT " + LaborFilters.EMPLOYEE_NAME
                + " AS employee,"
                + " t.entry_kind AS entryKind,"
                + " t.started_at AS startedAt,"
                + " t.ended_at AS endedAt,"
                + " TIMESTAMPDIFF(MINUTE, t.started_at,"
                + " COALESCE(t.ended_at, t.started_at)) AS minutes,"
                + " COALESCE(w.work_order_number, '') AS woNumber"
                + " FROM time_entries t"
                + " JOIN employees e ON e.employee_id = t.employee_id"
                + " LEFT JOIN work_orders w ON w.work_order_id ="
                + " t.work_order_id"
                + where
                + " ORDER BY t.started_at DESC, t.time_entry_id DESC";

        String countQuery = "SELECT COUNT(*)"
                + " FROM time_entries t"
                + " JOIN employees e ON e.employee_id = t.employee_id"
                + " LEFT JOIN work_orders w ON w.work_order_id ="
                + " t.work_order_id"
                + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptEmployeePunches", "rptEmpPunchesAll",
                "rptEmpPunchesEmp");
    }
}

package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Employee installed parts: legacy rptEmpInstalledParts. Parts lines
 * attributed to the mechanic who performed the related labor; when the
 * parts line is not tied to a labor line, the WO's assigned mechanic
 * is used (imported population has work_order_parts.work_order_labor_id
 * NULL throughout, verified 2026-12-10, so the employee column is
 * mostly blank for historical rows).
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (WO created date, inclusive).
 */
@Component
public class EmpInstalledPartsReport implements ReportFamily {

    private final ReportService reports;

    public EmpInstalledPartsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "emp-installed-parts";
    }

    @Override
    public String reportName() {
        return "Employee Installed Parts";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("employee", "Employee"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("partDescription", "Part"),
                ReportService.Column.number("quantity", "Qty"),
                ReportService.Column.money("unitPrice", "Unit Price"),
                ReportService.Column.money("partTotal", "Total")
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
            where.append(" AND COALESCE(wl.employee_id,"
                    + " w.assigned_employee_id) = ?");
            args.add(employee);
        }
        LaborFilters.dateClause(where, args, "w.created_at",
                params.from(), params.to());

        String baseQuery = "SELECT " + LaborFilters.EMPLOYEE_NAME
                + " AS employee,"
                + " w.work_order_number AS woNumber,"
                + " wp.description AS partDescription,"
                + " wp.quantity AS quantity,"
                + " wp.unit_price AS unitPrice,"
                + " ROUND(wp.quantity * wp.unit_price, 2) AS partTotal"
                + " FROM work_order_parts wp"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wp.work_order_id"
                + " LEFT JOIN work_order_labor wl ON wl.work_order_labor_id ="
                + " wp.work_order_labor_id"
                + " LEFT JOIN employees e ON e.employee_id ="
                + " COALESCE(wl.employee_id, w.assigned_employee_id)"
                + where
                + " ORDER BY w.work_order_number, wp.line_number";

        String countQuery = "SELECT COUNT(*)"
                + " FROM work_order_parts wp"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wp.work_order_id"
                + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptEmpInstalledParts");
    }
}

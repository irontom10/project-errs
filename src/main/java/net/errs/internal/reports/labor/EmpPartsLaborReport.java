package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Employee parts/labor subtotals: legacy rptEmpPartsandLabor with the
 * labor-only (rptEmpLaborSub) and parts-only (rptEmpPartsSub) variants
 * consolidated — one row per employee with labor hours/billed amount
 * and installed-parts quantity/amount plus the combined grand total.
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (WO created date, inclusive).
 */
@Component
public class EmpPartsLaborReport implements ReportFamily {

    private final ReportService reports;

    public EmpPartsLaborReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "emp-parts-labor";
    }

    @Override
    public String reportName() {
        return "Employee Parts/Labor";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("employee", "Employee"),
                ReportService.Column.number("laborHours", "Labor Hours"),
                ReportService.Column.money("laborTotal", "Labor Total"),
                ReportService.Column.number("partsQty", "Parts Qty"),
                ReportService.Column.money("partsTotal", "Parts Total"),
                ReportService.Column.money("grandTotal", "Grand Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        Long employee = LaborFilters.num(params.filters(), "employee");

        // Labor subquery (shop-isolated via work_orders).
        StringBuilder laborWhere = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                + " AND wl.employee_id IS NOT NULL");
        args.add(reports.engines().engine().config().shopId());
        LaborFilters.dateClause(laborWhere, args, "w.created_at",
                params.from(), params.to());
        String laborSub = " (SELECT wl.employee_id AS emp_id,"
                + " SUM(COALESCE(wl.estimated_hours, 0)) AS labor_hours,"
                + " SUM(ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * wl.hourly_rate, 2)) AS labor_total"
                + " FROM work_order_labor wl"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wl.work_order_id"
                + laborWhere
                + " GROUP BY wl.employee_id) l";

        // Parts subquery: employee = labor-line mechanic, falling back
        // to the WO's assigned mechanic.
        StringBuilder partsWhere = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL");
        args.add(reports.engines().engine().config().shopId());
        LaborFilters.dateClause(partsWhere, args, "w.created_at",
                params.from(), params.to());
        String partsSub = " (SELECT COALESCE(wl.employee_id,"
                + " w.assigned_employee_id) AS emp_id,"
                + " SUM(wp.quantity) AS parts_qty,"
                + " SUM(ROUND(wp.quantity * wp.unit_price, 2))"
                + " AS parts_total"
                + " FROM work_order_parts wp"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wp.work_order_id"
                + " LEFT JOIN work_order_labor wl"
                + " ON wl.work_order_labor_id = wp.work_order_labor_id"
                + partsWhere
                + " GROUP BY COALESCE(wl.employee_id,"
                + " w.assigned_employee_id)) p";

        String outerWhere = employee == null ? "" : " WHERE e.employee_id = ?";
        if (employee != null) {
            args.add(employee);
        }

        String baseQuery = "SELECT " + LaborFilters.EMPLOYEE_NAME
                + " AS employee,"
                + " COALESCE(l.labor_hours, 0) AS laborHours,"
                + " COALESCE(l.labor_total, 0) AS laborTotal,"
                + " COALESCE(p.parts_qty, 0) AS partsQty,"
                + " COALESCE(p.parts_total, 0) AS partsTotal,"
                + " COALESCE(l.labor_total, 0) + COALESCE(p.parts_total, 0)"
                + " AS grandTotal"
                + " FROM employees e"
                + " LEFT JOIN" + laborSub
                + " ON l.emp_id = e.employee_id"
                + " LEFT JOIN" + partsSub
                + " ON p.emp_id = e.employee_id"
                + outerWhere
                + " ORDER BY employee";

        // Count keeps the same LEFT JOIN structure so both queries bind
        // identical parameter sequences (grouped subqueries are 1:1 on
        // emp_id and cannot change the employee row count).
        String countQuery = "SELECT COUNT(*) FROM employees e"
                + " LEFT JOIN" + laborSub
                + " ON l.emp_id = e.employee_id"
                + " LEFT JOIN" + partsSub
                + " ON p.emp_id = e.employee_id"
                + outerWhere;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptEmpPartsandLabor", "rptEmpLaborSub",
                "rptEmpPartsSub");
    }
}

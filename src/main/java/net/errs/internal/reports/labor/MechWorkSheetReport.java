package net.errs.internal.reports.labor;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Mechanic worksheet: legacy rptMechWorkSheet and its variants
 * (rptDougMechWorkSheet, rptMechWorkSheetLabor,
 * rptMechWorkSheetPartsLabor, rptMechWorkSheetPartsPriceNo) — one row
 * per mechanic x WO: labor lines, hours, billed labor (per-line
 * round_half_up(rate x hours, 2) as the engine posts) and the WO's
 * parts total (PartsLabor/PartsPriceNo variants add the parts column;
 * Doug variant is a shop-template alias).
 *
 * <p>Filters: {@code employee} (employee id), {@code from}/{@code to}
 * (WO created date, inclusive).
 */
@Component
public class MechWorkSheetReport implements ReportFamily {

    private final ReportService reports;

    public MechWorkSheetReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "mech-worksheet";
    }

    @Override
    public String reportName() {
        return "Mechanic Worksheet";
    }

    @Override
    public String category() {
        return "Labor-Employee";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("employee", "Mechanic"),
                ReportService.Column.number("laborLines", "Labor Lines"),
                ReportService.Column.number("hours", "Hours"),
                ReportService.Column.money("laborAmount", "Labor"),
                ReportService.Column.money("partsAmount", "Parts"),
                ReportService.Column.money("total", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        // Placeholder order follows SQL text order: the parts derived
        // table (in the shared FROM segment) binds the shop first,
        // then the main WHERE params.
        args.add(reports.engines().engine().config().shopId());
        args.add(reports.engines().engine().config().shopId());
        Long employee = LaborFilters.num(params.filters(), "employee");

        StringBuilder where = new StringBuilder(
                " WHERE w.shop_id = ? AND w.deleted_at IS NULL"
                + " AND wl.employee_id IS NOT NULL");
        if (employee != null) {
            where.append(" AND wl.employee_id = ?");
            args.add(employee);
        }
        LaborFilters.dateClause(where, args, "w.created_at",
                params.from(), params.to());

        // Parts aggregated per WO in a derived table: joining
        // work_order_parts directly would fan out across labor lines
        // and double-count parts money. Shared by base and count so
        // both bind identical parameter sequences.
        String fromJoins = " FROM work_order_labor wl"
                + " JOIN work_orders w ON w.work_order_id ="
                + " wl.work_order_id"
                + " JOIN employees e ON e.employee_id ="
                + " wl.employee_id"
                + " LEFT JOIN (SELECT wp.work_order_id AS wo_id,"
                + " SUM(ROUND(wp.quantity * wp.unit_price, 2))"
                + " AS parts_amount"
                + " FROM work_order_parts wp"
                + " JOIN work_orders w2 ON w2.work_order_id ="
                + " wp.work_order_id"
                + " WHERE w2.shop_id = ? AND w2.deleted_at IS NULL"
                + " GROUP BY wp.work_order_id) p"
                + " ON p.wo_id = w.work_order_id";

        String baseQuery = "SELECT w.work_order_number AS woNumber,"
                + " " + LaborFilters.EMPLOYEE_NAME + " AS employee,"
                + " COUNT(wl.work_order_labor_id) AS laborLines,"
                + " COALESCE(SUM(COALESCE(wl.estimated_hours, 0)), 0)"
                + " AS hours,"
                + " COALESCE(SUM(ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * wl.hourly_rate, 2)), 0) AS laborAmount,"
                + " COALESCE(p.parts_amount, 0) AS partsAmount,"
                + " COALESCE(SUM(ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * wl.hourly_rate, 2)), 0) +"
                + " COALESCE(p.parts_amount, 0) AS total"
                + fromJoins + where
                + " GROUP BY w.work_order_id, w.work_order_number,"
                + " e.employee_id, e.first_name, e.last_name,"
                + " p.parts_amount"
                + " ORDER BY w.work_order_number";

        String countQuery = "SELECT COUNT(*) FROM ("
                + " SELECT wl.work_order_labor_id" + fromJoins + where
                + " GROUP BY w.work_order_id, wl.employee_id"
                + ") g";

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of(
                "rptMechWorkSheet",
                "rptDougMechWorkSheet",
                "rptMechWorkSheetLabor",
                "rptMechWorkSheetPartsLabor",
                "rptMechWorkSheetPartsPriceNo"
        );
    }
}

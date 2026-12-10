package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Tire Depot family (tire-depot): shop template variant with labor and
 * parts detail per WO. Consolidates Tire Depot Labor, Tire Depot Labor QE,
 * Tire Depot Parts and Tire Depot Parts QE (kb/12-report-matrix); the
 * "section" (labor/parts/qe) and "template" filters pass through to the
 * result metadata for template selection.
 */
@Component
public class TireDepotReport extends WoReportSupport implements ReportFamily {

    public TireDepotReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "tire-depot";
    }

    @Override
    public String reportName() {
        return "Tire Depot";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.number("laborHours", "Labor Hours"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.number("partCount", "Parts"),
                ReportService.Column.money("partsTotal", "Parts Total"),
                ReportService.Column.money("grandTotal", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = woJoins() + "\n"
                + "WHERE w.shop_id = ?\n"
                + "  AND w.deleted_at IS NULL";
        fromWhere += dateTimeRange("w.received_at", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);

        String selectWo = """
                SELECT w.work_order_number AS woNumber,
                       DATE(w.received_at) AS woDate,
                """.stripTrailing() + "\n"
                + customerVehicle() + "\n"
                + "(SELECT COALESCE(SUM(COALESCE(wl.estimated_hours, 0)), 0)\n"
                + "   FROM work_order_labor wl\n"
                + "  WHERE wl.work_order_id = w.work_order_id)\n"
                + "    AS laborHours,\n"
                + "(SELECT COUNT(*) FROM work_order_parts wp\n"
                + "  WHERE wp.work_order_id = w.work_order_id)\n"
                + "    AS partCount,\n"
                + woAmounts() + "\n"
                + fromWhere;

        String baseQuery = "SELECT t.*, t.laborTotal + t.partsTotal"
                + " + t.subletTotal AS grandTotal FROM (" + selectWo
                + ") t ORDER BY t.woDate DESC, t.woNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + selectWo + ") t";
        String totalsQuery = "SELECT COALESCE(SUM(t.laborHours), 0)"
                + " AS laborHours,"
                + " COALESCE(SUM(t.laborTotal), 0) AS laborTotal,"
                + " COALESCE(SUM(t.partCount), 0) AS partCount,"
                + " COALESCE(SUM(t.partsTotal), 0) AS partsTotal,"
                + " COALESCE(SUM(t.laborTotal + t.partsTotal"
                + " + t.subletTotal), 0) AS grandTotal"
                + " FROM (" + selectWo + ") t";

        return withTemplate(execute(baseQuery, countQuery, totalsQuery,
                args, params, columns()), params);
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("Tire Depot Labor", "Tire Depot Labor QE",
                "Tire Depot Parts", "Tire Depot Parts QE");
    }
}

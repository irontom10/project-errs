package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * RO Totals family (ro-totals): legacy rptROTotals + rptROTotalsShop
 * (shop variant consolidated; the dev instance serves one shop, so the
 * shop variant differs only in template — passed through as the
 * "template" filter). Per-WO labor/parts/sublet totals over a received
 * date range with optional service-writer filter.
 */
@Component
public class RoTotalsReport extends WoReportSupport implements ReportFamily {

    public RoTotalsReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "ro-totals";
    }

    @Override
    public String reportName() {
        return "RO Totals";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("receivedDate", "Received"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("writer", "Writer"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotal", "Parts"),
                ReportService.Column.money("subletTotal", "Sublet"),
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
        fromWhere += filterEqId("writerId", "w.assigned_employee_id",
                params, args);
        fromWhere += filterEq("status", "w.status", params, args);

        String selectWo = """
                SELECT w.work_order_number AS woNumber,
                       DATE(w.received_at) AS receivedDate,
                       w.status AS status,
                """.stripTrailing() + "\n"
                + customerVehicle() + "\n"
                + "CONCAT(COALESCE(e.first_name, ''), ' ', "
                + "COALESCE(e.last_name, '')) AS writer,\n"
                + woAmounts() + "\n"
                + fromWhere;

        String baseQuery = "SELECT t.*, t.laborTotal + t.partsTotal"
                + " + t.subletTotal AS grandTotal FROM (" + selectWo
                + ") t ORDER BY t.receivedDate DESC, t.woNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + selectWo + ") t";
        String totalsQuery = "SELECT " + woAmountTotals()
                + " FROM (" + selectWo + ") t";

        return withTemplate(execute(baseQuery, countQuery, totalsQuery,
                args, params, columns()), params);
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptROTotals", "rptROTotalsShop");
    }
}

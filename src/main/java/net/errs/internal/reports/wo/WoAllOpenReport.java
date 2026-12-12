package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * All Open Work Orders (wo-all-open): legacy rptAllOpenWorkOrders.
 * Active work orders (status open/in_progress/waiting — not yet finished,
 * invoiced, closed or void) with per-WO labor/parts/sublet totals.
 * Filters: received-date range, customerId, writerId (service writer).
 */
@Component
public class WoAllOpenReport extends WoReportSupport implements ReportFamily {

    public WoAllOpenReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-all-open";
    }

    @Override
    public String reportName() {
        return "All Open Work Orders";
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
                ReportService.Column.text("vehicle", "Vehicle"),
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
                + "  AND w.deleted_at IS NULL\n"
                + "  AND w.status IN ('open', 'in_progress', 'waiting')"
                + " AND w.work_order_number NOT LIKE '%OC%'";
        fromWhere += dateTimeRange("w.received_at", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);
        fromWhere += filterEqId("writerId", "w.assigned_employee_id",
                params, args);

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

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAllOpenWorkOrders");
    }
}

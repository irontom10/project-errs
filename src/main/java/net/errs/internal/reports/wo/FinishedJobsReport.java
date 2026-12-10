package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Finished Jobs family (finished-jobs): completed/invoiced/closed work
 * orders with totals. Consolidates rptFinishedJobs, rptFinishedJobsCustomer
 * (customerId filter), rptFinishedJobsTotals and rptFinishedJobsCustomerTotals
 * (dataset-wide grand totals, kb/12-report-matrix). Date range applies to
 * completed_at.
 */
@Component
public class FinishedJobsReport extends WoReportSupport
        implements ReportFamily {

    public FinishedJobsReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "finished-jobs";
    }

    @Override
    public String reportName() {
        return "Finished Jobs";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("completedDate", "Completed"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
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
                + "  AND w.status IN ('completed', 'invoiced', 'closed')";
        fromWhere += dateTimeRange("w.completed_at", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);

        String selectWo = """
                SELECT w.work_order_number AS woNumber,
                       DATE(w.completed_at) AS completedDate,
                       w.status AS status,
                """.stripTrailing() + "\n"
                + customerVehicle() + "\n"
                + woAmounts() + "\n"
                + fromWhere;

        String baseQuery = "SELECT t.*, t.laborTotal + t.partsTotal"
                + " + t.subletTotal AS grandTotal FROM (" + selectWo
                + ") t ORDER BY t.completedDate DESC, t.woNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + selectWo + ") t";
        String totalsQuery = "SELECT " + woAmountTotals()
                + " FROM (" + selectWo + ") t";

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptFinishedJobs", "rptFinishedJobsCustomer",
                "rptFinishedJobsCustomerTotals", "rptFinishedJobsTotals");
    }
}

package net.errs.internal.reports.customers;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer WO Detail report: legacy rptCustomerDetailWO + rptCustomerDetailWOSub.
 * Customer work order detail with subreports.
 */
@Component
public class CustomerWoDetailReport implements ReportFamily {

    private final ReportService reports;

    public CustomerWoDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-wo-detail";
    }

    @Override
    public String reportName() {
        return "Customer WO Detail";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.money("woTotal", "WO Total"),
                ReportService.Column.text("status", "Status")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       w.work_order_number AS woNumber,
                       w.created_at AS woDate,
                       COALESCE(i.total_amount, 0) AS woTotal,
                       w.status
                FROM customers c
                JOIN work_orders w ON w.customer_id = c.customer_id
                LEFT JOIN invoices i ON i.work_order_id = w.work_order_id
                WHERE c.deleted_at IS NULL
                ORDER BY w.created_at DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM work_orders w
                JOIN customers c ON c.customer_id = w.customer_id
                WHERE c.deleted_at IS NULL
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomerDetailWO", "rptCustomerDetailWOSub");
    }
}
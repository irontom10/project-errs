package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Detail report: legacy rptCustomerDetail + subreports (OCSSub, VehicleSub, WO, WOSub).
 * Detailed customer information with vehicles and WOs.
 */
@Component
public class CustomerDetailReport implements ReportFamily {

    private final ReportService reports;

    public CustomerDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-detail";
    }

    @Override
    public String reportName() {
        return "Customer Detail";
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
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.number("woCount", "WO Count"),
                ReportService.Column.money("totalSpent", "Total Spent")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       COALESCE(c.first_name, '') AS firstName,
                       COALESCE(c.last_name, '') AS lastName,
                       COUNT(DISTINCT w.work_order_id) AS woCount,
                       COALESCE(SUM(i.total_amount), 0) AS totalSpent
                FROM customers c
                LEFT JOIN work_orders w ON w.customer_id = c.customer_id
                LEFT JOIN invoices i ON i.work_order_id = w.work_order_id
                    AND i.status IN ('issued', 'paid')
                WHERE c.deleted_at IS NULL
                GROUP BY c.customer_id
                ORDER BY c.company_name, c.last_name
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM customers c
                WHERE c.deleted_at IS NULL
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomerDetail", "rptCustomerDetailOCSSub",
                "rptCustomerDetailVehicleSub", "rptCustomerDetailWO",
                "rptCustomerDetailWOSub");
    }
}
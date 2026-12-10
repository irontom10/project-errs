package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Sub report: legacy rptCustomersSub.
 * Customer list subreport variant.
 */
@Component
public class CustomerSubReport implements ReportFamily {

    private final ReportService reports;

    public CustomerSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-sub";
    }

    @Override
    public String reportName() {
        return "Customer Sub";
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
                ReportService.Column.text("contactName", "Contact"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.text("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       TRIM(CONCAT(COALESCE(cc.first_name, ''), ' ',
                           COALESCE(cc.last_name, ''))) AS contactName,
                       COALESCE(cc.phone, '') AS phone,
                       COALESCE(SUM(i.total_amount), 0) - 
                           COALESCE(SUM(cp.amount), 0) AS balance
                FROM customers c
                LEFT JOIN customer_contacts cc ON cc.customer_id = c.customer_id
                LEFT JOIN invoices i ON i.customer_id = c.customer_id
                    AND i.status IN ('issued', 'paid')
                LEFT JOIN customer_payments cp ON cp.customer_id = c.customer_id
                WHERE c.deleted_at IS NULL
                GROUP BY c.customer_id
                ORDER BY c.company_name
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
        return List.of("rptCustomersSub");
    }
}
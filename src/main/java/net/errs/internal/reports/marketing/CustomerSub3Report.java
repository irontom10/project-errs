package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Sub 3 report: legacy rptCustomersSub3.
 * Customer list variant 3.
 */
@Component
public class CustomerSub3Report implements ReportFamily {

    private final ReportService reports;

    public CustomerSub3Report(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-sub3";
    }

    @Override
    public String reportName() {
        return "Customer Sub 3";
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
                ReportService.Column.text("email", "Email")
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
                       COALESCE(cc.email, '') AS email
                FROM customers c
                LEFT JOIN customer_contacts cc ON cc.customer_id = c.customer_id
                WHERE c.deleted_at IS NULL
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
        return List.of("rptCustomersSub3");
    }
}
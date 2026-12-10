package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Sub Alt 3 report: legacy rptCustomerSubAlt3.
 * Alternative customer list variant.
 */
@Component
public class CustomerSubAlt3Report implements ReportFamily {

    private final ReportService reports;

    public CustomerSubAlt3Report(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-sub-alt3";
    }

    @Override
    public String reportName() {
        return "Customer Sub Alt 3";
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
                ReportService.Column.text("city", "City")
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
                       COALESCE(ca.city, '') AS city
                FROM customers c
                LEFT JOIN customer_addresses ca ON ca.customer_id = c.customer_id
                    AND ca.is_primary = TRUE
                WHERE c.deleted_at IS NULL
                ORDER BY c.city, c.company_name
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
        return List.of("rptCustomerSubAlt3");
    }
}
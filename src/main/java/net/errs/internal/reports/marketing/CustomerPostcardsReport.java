package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Postcards report: legacy rptCustomerPostCards4167 + 
 * rptCustomerPostcards5389.
 * Postcard-sized customer lists for mail campaigns.
 */
@Component
public class CustomerPostcardsReport implements ReportFamily {

    private final ReportService reports;

    public CustomerPostcardsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "marketing-postcards";
    }

    @Override
    public String reportName() {
        return "Customer Postcards";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.text("address1", "Address"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("region", "Region"),
                ReportService.Column.text("postalCode", "Postal")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT COALESCE(c.company_name, '') AS companyName,
                       COALESCE(c.first_name, '') AS firstName,
                       COALESCE(c.last_name, '') AS lastName,
                       COALESCE(ca.address_line1, '') AS address1,
                       COALESCE(ca.city, '') AS city,
                       COALESCE(ca.region, '') AS region,
                       COALESCE(ca.postal_code, '') AS postalCode
                FROM customers c
                LEFT JOIN customer_addresses ca ON ca.customer_id = c.customer_id
                    AND ca.is_primary = TRUE
                WHERE c.deleted_at IS NULL
                ORDER BY c.last_name, c.first_name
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
        return List.of("rptCustomerPostCards4167", 
                "rptCustomerPostcards5389");
    }
}
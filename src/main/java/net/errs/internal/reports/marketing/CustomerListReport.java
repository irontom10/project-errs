package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer List report: legacy rptCustomersSub + variants (Sub, Sub3, Alt, Alt3, Custom, CustomAlt).
 * Lists customers with contact information.
 */
@Component
public class CustomerListReport implements ReportFamily {

    private final ReportService reports;

    public CustomerListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-list";
    }

    @Override
    public String reportName() {
        return "Customer List";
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
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.text("email", "Email"),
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
                       COALESCE(cc.phone, '') AS phone,
                       COALESCE(cc.email, '') AS email,
                       COALESCE(ca.city, '') AS city
                FROM customers c
                LEFT JOIN customer_contacts cc ON cc.customer_id = c.customer_id
                LEFT JOIN customer_addresses ca ON ca.customer_id = c.customer_id
                    AND ca.is_primary = TRUE
                WHERE c.deleted_at IS NULL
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
        return List.of("rptCustomersSub", "rptCustomersSub3",
                "rptCustomerSubAlt", "rptCustomerSubAlt3",
                "rptCustomerSubCustom", "rptCustomerSubCustomAlt");
    }
}
package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Sub Custom report: legacy rptCustomerSubCustom.
 * Custom customer list variant.
 */
@Component
public class CustomerSubCustomReport implements ReportFamily {

    private final ReportService reports;

    public CustomerSubCustomReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-sub-custom";
    }

    @Override
    public String reportName() {
        return "Customer Sub Custom";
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
                ReportService.Column.text("address", "Address"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("phone", "Phone")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       TRIM(CONCAT(COALESCE(ca.address_line1, ''), ' ',
                           COALESCE(ca.address_line2, ''))) AS address,
                       COALESCE(ca.city, '') AS city,
                       COALESCE(cc.phone, '') AS phone
                FROM customers c
                LEFT JOIN customer_addresses ca ON ca.customer_id = c.customer_id
                    AND ca.is_primary = TRUE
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
        return List.of("rptCustomerSubCustom");
    }
}
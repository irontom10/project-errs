package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Email Customer List report: legacy rptEmailCustList + 
 * rptEmailCustListOnlyEmailAddrs.
 * Customer email addresses for marketing.
 */
@Component
public class EmailCustomerListReport implements ReportFamily {

    private final ReportService reports;

    public EmailCustomerListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "email-cust-list";
    }

    @Override
    public String reportName() {
        return "Email Customer List";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("email", "Email"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT DISTINCT cc.email AS email,
                       COALESCE(c.company_name, '') AS companyName,
                       COALESCE(c.first_name, '') AS firstName,
                       COALESCE(c.last_name, '') AS lastName
                FROM customers c
                JOIN customer_contacts cc ON cc.customer_id = c.customer_id
                WHERE c.deleted_at IS NULL
                  AND cc.email IS NOT NULL
                  AND cc.email != ''
                ORDER BY cc.email
                """;
        
        String countQuery = """
                SELECT COUNT(DISTINCT cc.email)
                FROM customers c
                JOIN customer_contacts cc ON cc.customer_id = c.customer_id
                WHERE c.deleted_at IS NULL
                  AND cc.email IS NOT NULL
                  AND cc.email != ''
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptEmailCustList", 
                "rptEmailCustListOnlyEmailAddrs");
    }
}
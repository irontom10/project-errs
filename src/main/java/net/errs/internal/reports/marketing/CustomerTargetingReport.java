package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Targeting report: legacy rptCustNotWithin + rptCustWithin.
 * Customers within/outside date range for marketing campaigns.
 */
@Component
public class CustomerTargetingReport implements ReportFamily {

    private final ReportService reports;

    public CustomerTargetingReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cust-targeting";
    }

    @Override
    public String reportName() {
        return "Customer Targeting";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.text("email", "Email"),
                ReportService.Column.date("lastService", "Last Service")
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
                       COALESCE(cc.email, '') AS email,
                       MAX(w.created_at) AS lastService
                FROM customers c
                LEFT JOIN customer_contacts cc ON cc.customer_id = c.customer_id
                LEFT JOIN work_orders w ON w.customer_id = c.customer_id
                WHERE c.deleted_at IS NULL
                GROUP BY c.customer_id
                HAVING (? IS NULL OR MAX(w.created_at) >= ?)
                   AND (? IS NULL OR MAX(w.created_at) <= ?)
                ORDER BY c.company_name, c.last_name
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM customers c
                WHERE c.deleted_at IS NULL
                """;
        
        List<Object> paramsList = List.of(
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustNotWithin", "rptCustWithin");
    }
}
package net.errs.internal.reports.unclassified;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * COM (Customer Order Management) report: legacy rptComCustList + variants.
 * Customer order/detail report family.
 */
@Component
public class ComCustomerReport implements ReportFamily {

    private final ReportService reports;

    public ComCustomerReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "com-family";
    }

    @Override
    public String reportName() {
        return "COM Customer Report";
    }

    @Override
    public String category() {
        return "unclassified";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.number("woCount", "WO Count")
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
                       COUNT(w.work_order_id) AS woCount
                FROM customers c
                LEFT JOIN work_orders w ON w.customer_id = c.customer_id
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
        return List.of("rptComCustList", "rptCOMDetail", 
                "rptCOMLabor", "rptCOMPart");
    }
}
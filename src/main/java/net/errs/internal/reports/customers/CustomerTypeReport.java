package net.errs.internal.reports.customers;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Type report: legacy rptCustType.
 * Customers grouped by type (retail, commercial, etc.).
 */
@Component
public class CustomerTypeReport implements ReportFamily {

    private final ReportService reports;

    public CustomerTypeReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cust-type";
    }

    @Override
    public String reportName() {
        return "Customer Type";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerType", "Type"),
                ReportService.Column.number("customerCount", "Customer Count"),
                ReportService.Column.money("totalSpent", "Total Spent")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT COALESCE(c.customer_type, 'Unknown') AS customerType,
                       COUNT(*) AS customerCount,
                       COALESCE(SUM(i.total_amount), 0) AS totalSpent
                FROM customers c
                LEFT JOIN work_orders w ON w.customer_id = c.customer_id
                LEFT JOIN invoices i ON i.work_order_id = w.work_order_id
                    AND i.status IN ('issued', 'paid')
                WHERE c.deleted_at IS NULL
                GROUP BY c.customer_type
                ORDER BY customerCount DESC
                """;
        
        String countQuery = """
                SELECT COUNT(DISTINCT COALESCE(c.customer_type, 'Unknown'))
                FROM customers c
                WHERE c.deleted_at IS NULL
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustType");
    }
}
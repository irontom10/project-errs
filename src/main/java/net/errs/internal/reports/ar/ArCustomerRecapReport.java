package net.errs.internal.reports.ar;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Customer Recap report: legacy rptARCustRecap.
 * Customer AR recap with balance summary.
 */
@Component
public class ArCustomerRecapReport implements ReportFamily {

    private final ReportService reports;

    public ArCustomerRecapReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-cust-recap";
    }

    @Override
    public String reportName() {
        return "AR Customer Recap";
    }

    @Override
    public String category() {
        return "AR";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.money("totalCharges", "Charges"),
                ReportService.Column.money("totalPayments", "Payments"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customerName,
                       COALESCE(SUM(i.total_amount), 0) AS totalCharges,
                       COALESCE(SUM(cp.amount), 0) AS totalPayments,
                       COALESCE(SUM(i.total_amount), 0) - 
                           COALESCE(SUM(cp.amount), 0) AS balance
                FROM customers c
                LEFT JOIN invoices i ON i.customer_id = c.customer_id
                    AND i.status IN ('issued', 'paid')
                LEFT JOIN customer_payments cp ON cp.customer_id = c.customer_id
                WHERE c.deleted_at IS NULL
                GROUP BY c.customer_id
                HAVING balance != 0
                ORDER BY balance DESC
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
        return List.of("rptARCustRecap");
    }
}
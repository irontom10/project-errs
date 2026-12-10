package net.errs.internal.reports.ar;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Aging Summary report: legacy rptARSummaryAging.
 * Summary of AR balances by aging bucket.
 */
@Component
public class ArAgingSummaryReport implements ReportFamily {

    private final ReportService reports;

    public ArAgingSummaryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-aging-summary";
    }

    @Override
    public String reportName() {
        return "AR Aging Summary";
    }

    @Override
    public String category() {
        return "AR";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("agingBucket", "Aging Bucket"),
                ReportService.Column.number("invoiceCount", "Invoice Count"),
                ReportService.Column.money("totalAmount", "Total Amount"),
                ReportService.Column.money("totalPaid", "Total Paid"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT 
                    CASE 
                        WHEN DATEDIFF(CURDATE(), i.issued_on) <= 30 THEN '0-30'
                        WHEN DATEDIFF(CURDATE(), i.issued_on) <= 60 THEN '31-60'
                        WHEN DATEDIFF(CURDATE(), i.issued_on) <= 90 THEN '61-90'
                        ELSE '90+'
                    END AS agingBucket,
                    COUNT(*) AS invoiceCount,
                    COALESCE(SUM(i.total_amount), 0) AS totalAmount,
                    COALESCE(SUM(
                        SELECT SUM(amount) FROM customer_payment_allocations 
                        WHERE invoice_id = i.invoice_id
                    ), 0) AS totalPaid,
                    COALESCE(SUM(i.total_amount), 0) - COALESCE(SUM(
                        SELECT SUM(amount) FROM customer_payment_allocations 
                        WHERE invoice_id = i.invoice_id
                    ), 0) AS balance
                FROM invoices i
                WHERE i.status = 'issued'
                GROUP BY agingBucket
                ORDER BY agingBucket
                """;
        
        String countQuery = """
                SELECT COUNT(DISTINCT 
                    CASE 
                        WHEN DATEDIFF(CURDATE(), i.issued_on) <= 30 THEN '0-30'
                        WHEN DATEDIFF(CURDATE(), i.issued_on) <= 60 THEN '31-60'
                        WHEN DATEDIFF(CURDATE(), i.issued_on) <= 90 THEN '61-90'
                        ELSE '90+'
                    END)
                FROM invoices i
                WHERE i.status = 'issued'
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptARSummaryAging");
    }
}
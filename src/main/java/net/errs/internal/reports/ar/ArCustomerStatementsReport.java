package net.errs.internal.reports.ar;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Customer Statements report: legacy rptARCustomerStatements + 
 * rptARCustStateSingle variant.
 * Customer statement with invoices and payments.
 */
@Component
public class ArCustomerStatementsReport implements ReportFamily {

    private final ReportService reports;

    public ArCustomerStatementsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-statements";
    }

    @Override
    public String reportName() {
        return "AR Customer Statements";
    }

    @Override
    public String category() {
        return "AR";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "Customer ID"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.text("invoiceNumber", "Invoice #"),
                ReportService.Column.date("issuedOn", "Issued"),
                ReportService.Column.money("totalAmount", "Total"),
                ReportService.Column.money("paidAmount", "Paid"),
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
                       i.invoice_number AS invoiceNumber,
                       i.issued_on AS issuedOn,
                       i.total_amount AS totalAmount,
                       COALESCE(SUM(
                           SELECT SUM(amount) FROM customer_payment_allocations 
                           WHERE invoice_id = i.invoice_id
                       ), 0) AS paidAmount,
                       i.total_amount - COALESCE(SUM(
                           SELECT SUM(amount) FROM customer_payment_allocations 
                           WHERE invoice_id = i.invoice_id
                       ), 0) AS balance
                FROM invoices i
                JOIN customers c ON c.customer_id = i.customer_id
                WHERE i.status IN ('issued', 'paid')
                ORDER BY c.customer_id, i.issued_on
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM invoices i
                WHERE i.status IN ('issued', 'paid')
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptARCustomerStatements", "rptARCustStateSingle");
    }
}
package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Invoice Summary (invoice-summary): legacy rptInvoiceSummary.
 * Per-invoice summary (header amounts + line count) for issued/paid
 * invoices within a date range (issued_on). Dataset-wide grand totals
 * replace page totals.
 */
@Component
public class InvoiceSummaryReport extends WoReportSupport
        implements ReportFamily {

    public InvoiceSummaryReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "invoice-summary";
    }

    @Override
    public String reportName() {
        return "Invoice Summary";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("invoiceNumber", "Invoice #"),
                ReportService.Column.date("invoiceDate", "Invoice Date"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.number("lineCount", "Lines"),
                ReportService.Column.money("subtotal", "Subtotal"),
                ReportService.Column.money("taxTotal", "Tax"),
                ReportService.Column.money("grandTotal", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM invoices i
                JOIN work_orders w ON w.work_order_id = i.work_order_id
                JOIN customers c ON c.customer_id = i.customer_id
                WHERE i.shop_id = ?
                  AND i.status <> 'void'
                """;
        fromWhere += dateRange("i.issued_on", params, args);
        fromWhere += filterEqId("customerId", "i.customer_id", params, args);

        String selectInv = """
                SELECT i.invoice_number AS invoiceNumber,
                       i.issued_on AS invoiceDate,
                       i.status AS status,
                       w.work_order_number AS woNumber,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       (SELECT COUNT(*) FROM invoice_lines il
                         WHERE il.invoice_id = i.invoice_id) AS lineCount,
                       i.subtotal AS subtotal,
                       i.tax_amount AS taxTotal,
                       i.total_amount AS grandTotal
                """.stripTrailing() + "\n" + fromWhere;

        String baseQuery = selectInv
                + " ORDER BY i.issued_on DESC, i.invoice_number";
        String countQuery = "SELECT COUNT(*) " + fromWhere;
        String totalsQuery = "SELECT COALESCE(SUM(t.lineCount), 0)"
                + " AS lineCount,"
                + " COALESCE(SUM(t.subtotal), 0) AS subtotal,"
                + " COALESCE(SUM(t.taxTotal), 0) AS taxTotal,"
                + " COALESCE(SUM(t.grandTotal), 0) AS grandTotal"
                + " FROM (" + selectInv + ") t";

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInvoiceSummary");
    }
}

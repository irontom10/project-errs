package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Closed WO Invoice family (wo-invoice-closed): invoiced work orders whose
 * status is 'closed'. Consolidates FloridaClosed, rptInvoiceClosed1-3
 * (kb/12-report-matrix). Same billed-amount semantics as wo-invoice;
 * the status predicate is the only difference from the open invoice family.
 */
@Component
public class WoInvoiceClosedReport extends WoReportSupport
        implements ReportFamily {

    public WoInvoiceClosedReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-invoice-closed";
    }

    @Override
    public String reportName() {
        return "WO Invoice (Closed)";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("invoiceNumber", "Invoice #"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("invoiceDate", "Invoice Date"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotal", "Parts"),
                ReportService.Column.money("subletTotal", "Sublet"),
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
                LEFT JOIN assets a ON a.asset_id = w.asset_id
                WHERE i.shop_id = ?
                  AND w.deleted_at IS NULL
                  AND w.status = 'closed'
                  AND i.status <> 'void'
                """;
        fromWhere += dateTimeRange("i.issued_on", params, args)
                + filterEqId("customerId", "i.customer_id", params, args);

        String selectInv = """
                SELECT i.invoice_number AS invoiceNumber,
                       w.work_order_number AS woNumber,
                       i.issued_on AS invoiceDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       COALESCE(a.unit_number, '') AS vehicle,
                       (SELECT COALESCE(SUM(il.line_subtotal), 0)
                          FROM invoice_lines il
                         WHERE il.invoice_id = i.invoice_id
                           AND il.line_kind = 'labor') AS laborTotal,
                       (SELECT COALESCE(SUM(il.line_subtotal), 0)
                          FROM invoice_lines il
                         WHERE il.invoice_id = i.invoice_id
                           AND il.line_kind = 'part') AS partsTotal,
                       (SELECT COALESCE(SUM(il.line_subtotal), 0)
                          FROM invoice_lines il
                         WHERE il.invoice_id = i.invoice_id
                           AND il.line_kind = 'sublet') AS subletTotal,
                       i.tax_amount AS taxTotal,
                       i.total_amount AS grandTotal
                """.stripTrailing() + "\n" + fromWhere;

        String baseQuery = selectInv + " ORDER BY i.issued_on DESC,"
                + " i.invoice_number";
        String countQuery = "SELECT COUNT(*) " + fromWhere;
        String totalsQuery = "SELECT COALESCE(SUM(t.laborTotal), 0)"
                + " AS laborTotal,"
                + " COALESCE(SUM(t.partsTotal), 0) AS partsTotal,"
                + " COALESCE(SUM(t.subletTotal), 0) AS subletTotal,"
                + " COALESCE(SUM(t.taxTotal), 0) AS taxTotal,"
                + " COALESCE(SUM(t.grandTotal), 0) AS grandTotal"
                + " FROM (" + selectInv + ") t";

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("FloridaClosed", "rptInvoiceClosed1",
                "rptInvoiceClosed2", "rptInvoiceClosed3");
    }
}

package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * WO Invoice report family (wo-invoice): per-invoice billed breakdown.
 *
 * <p>Consolidates 23 legacy report objects: the shop template variants
 * (FAST Invoice, Florida, NissanHonda, Rennsport, Santa Ana Diesel — the
 * template arrives as the "template" filter and is passed through to the
 * result metadata; the print template selects layout, not data) plus the
 * numbered invoice variants (rptInvoice1-3, rptInvoice3OC, rptInvoice3OCAT,
 * rptInvoice3Old) and the invoice subreports (labor/sublet/parts/vehicle/cost
 * subs, consolidated per kb/12-report-matrix).
 *
 * <p>Amounts are the invoiced amounts from invoice_lines by line kind
 * (labor/part/sublet/fee/discount); tax and grand total come from the
 * invoice header. No fan-out: one row per invoice, scalar aggregates.
 */
@Component
public class WoInvoiceReport extends WoReportSupport implements ReportFamily {

    public WoInvoiceReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-invoice";
    }

    @Override
    public String reportName() {
        return "WO Invoice";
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
                LEFT JOIN assets a ON a.asset_id = w.asset_id
                WHERE i.shop_id = ?
                  AND w.deleted_at IS NULL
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
                       i.subtotal AS subtotal,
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
                + " COALESCE(SUM(t.subtotal), 0) AS subtotal,"
                + " COALESCE(SUM(t.taxTotal), 0) AS taxTotal,"
                + " COALESCE(SUM(t.grandTotal), 0) AS grandTotal"
                + " FROM (" + selectInv + ") t";

        return withTemplate(execute(baseQuery, countQuery, totalsQuery,
                args, params, columns()), params);
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of(
                "FAST Invoice", "Florida", "NissanHonda", "Rennsport",
                "Santa Ana Diesel",
                "rptInvoice1", "rptInvoice2", "rptInvoice3",
                "rptInvoice3OC", "rptInvoice3OCAT", "rptInvoice3Old",
                "rptWOInvoiceLaborSub", "rptWOInvoiceLaborSubTotal",
                "rptWOInvoiceSubletSub", "rptWOInvoiceSubletSub3",
                "rptWOInvoiceSubletSubFlorida", "rptWOInvoiceSubletSubInv1",
                "rptWorkOrderPartsCostSub", "rptWorkorderPartsSub",
                "rptWorkOrderPartsSubNoHaz", "rptWorkOrderVehicleSub",
                "rptWorkOrderVehicleSub3", "rptWorkorderVehicleSubOld1");
    }
}

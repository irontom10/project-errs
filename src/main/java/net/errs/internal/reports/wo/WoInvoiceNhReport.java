package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * WO Invoice No-Haz family (wo-invoice-nh): invoice totals with the
 * hazardous charge excluded from parts. Consolidates rptWONHSLabor and
 * rptWONHSParts (kb/12-report-matrix). Parts amount = round2(qty x price)
 * + core charge + federal excise tax (no hazardous_charge).
 */
@Component
public class WoInvoiceNhReport extends WoReportSupport
        implements ReportFamily {

    public WoInvoiceNhReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-invoice-nh";
    }

    @Override
    public String reportName() {
        return "WO Invoice (No Haz)";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("invoiceNumber", "Invoice #"),
                ReportService.Column.date("invoiceDate", "Invoice Date"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotalNoHaz", "Parts (No Haz)"),
                ReportService.Column.money("subletTotal", "Sublet"),
                ReportService.Column.money("grandTotalNoHaz", "Total (No Haz)")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM work_orders w
                JOIN invoices i ON i.work_order_id = w.work_order_id
                JOIN customers c ON c.customer_id = w.customer_id
                LEFT JOIN assets a ON a.asset_id = w.asset_id
                WHERE i.shop_id = ?
                  AND w.deleted_at IS NULL
                  AND i.status <> 'void'
                """;
        fromWhere += dateTimeRange("i.issued_on", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);

        String selectRow = """
                SELECT w.work_order_number AS woNumber,
                       i.invoice_number AS invoiceNumber,
                       i.issued_on AS invoiceDate,
                """.stripTrailing() + "\n"
                + customerVehicle() + "\n"
                + "(SELECT COALESCE(SUM(il.line_subtotal), 0)\n"
                + "   FROM invoice_lines il\n"
                + "  WHERE il.invoice_id = i.invoice_id\n"
                + "    AND il.line_kind = 'labor') AS laborTotal,\n"
                + "(SELECT COALESCE(SUM(ROUND(wp.quantity * wp.unit_price, 2)\n"
                + "   + wp.core_charge + wp.federal_excise_tax), 0)\n"
                + "   FROM work_order_parts wp\n"
                + "  WHERE wp.work_order_id = w.work_order_id)\n"
                + "    AS partsTotalNoHaz,\n"
                + "(SELECT COALESCE(SUM(ROUND(ws.sale_price, 2)), 0)\n"
                + "   FROM work_order_sublets ws\n"
                + "  WHERE ws.work_order_id = w.work_order_id)\n"
                + "    AS subletTotal\n"
                + fromWhere;

        String baseQuery = "SELECT t.*, t.laborTotal + t.partsTotalNoHaz"
                + " + t.subletTotal AS grandTotalNoHaz FROM (" + selectRow
                + ") t ORDER BY t.invoiceDate DESC, t.invoiceNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + selectRow + ") t";
        String totalsQuery = "SELECT COALESCE(SUM(t.laborTotal), 0)"
                + " AS laborTotal,"
                + " COALESCE(SUM(t.partsTotalNoHaz), 0) AS partsTotalNoHaz,"
                + " COALESCE(SUM(t.subletTotal), 0) AS subletTotal,"
                + " COALESCE(SUM(t.laborTotal + t.partsTotalNoHaz"
                + " + t.subletTotal), 0) AS grandTotalNoHaz"
                + " FROM (" + selectRow + ") t";

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptWONHSLabor", "rptWONHSParts");
    }
}

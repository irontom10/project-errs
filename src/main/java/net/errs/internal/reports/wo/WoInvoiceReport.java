package net.errs.internal.reports.wo;

import java.util.List;
import java.util.Map;
import net.errs.common.engine.EngineHolder;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * WO Invoice report: consolidated FAST/Florida/NissanHonda/Rennsport invoice variants.
 * Legacy reports: FAST Invoice, Florida, NissanHonda, Rennsport (shop template variants).
 */
@Component
public class WoInvoiceReport implements ReportFamily {

    private final ReportService reports;

    public WoInvoiceReport(ReportService reports) {
        this.reports = reports;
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
        
        String baseQuery = """
                SELECT w.work_order_id AS woNumber,
                       i.issued_on AS invoiceDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       COALESCE(a.unit_number, '') AS vehicle,
                       COALESCE(SUM(CASE WHEN wl.line_number IS NOT NULL 
                           THEN wl.estimated_hours * wl.hourly_rate END), 0) AS laborTotal,
                       COALESCE(SUM(CASE WHEN wp.line_number IS NOT NULL 
                           THEN wp.quantity * wp.unit_price END), 0) AS partsTotal,
                       COALESCE(SUM(CASE WHEN ws.line_number IS NOT NULL 
                           THEN ws.sale_price END), 0) AS subletTotal,
                       COALESCE(SUM(i.tax_amount), 0) AS taxTotal,
                       COALESCE(SUM(i.total_amount), 0) AS grandTotal
                FROM work_orders w
                JOIN invoices i ON i.work_order_id = w.work_order_id
                JOIN customers c ON c.customer_id = w.customer_id
                LEFT JOIN assets a ON a.asset_id = w.asset_id
                LEFT JOIN work_order_labor wl ON wl.work_order_id = w.work_order_id
                LEFT JOIN work_order_parts wp ON wp.work_order_id = w.work_order_id
                LEFT JOIN work_order_sublets ws ON ws.work_order_id = w.work_order_id
                WHERE w.shop_id = ?
                GROUP BY w.work_order_id, i.invoice_id
                ORDER BY i.issued_on DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM work_orders w
                JOIN invoices i ON i.work_order_id = w.work_order_id
                WHERE w.shop_id = ?
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("FAST Invoice", "Florida", "NissanHonda", "Rennsport");
    }
}
package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Purchases DR report: legacy rptAPPurchasesDR.
 * Purchase detail by date range (DR = detail report).
 */
@Component
public class ApPurchasesDrReport implements ReportFamily {

    private final ReportService reports;

    public ApPurchasesDrReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-purchases";
    }

    @Override
    public String reportName() {
        return "AP Purchases";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.date("billDate", "Bill Date"),
                ReportService.Column.text("billNumber", "Bill #"),
                ReportService.Column.money("subtotal", "Subtotal"),
                ReportService.Column.money("taxAmount", "Tax"),
                ReportService.Column.money("totalAmount", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.name AS vendorName,
                       vb.bill_date AS billDate,
                       vb.vendor_invoice_number AS billNumber,
                       vb.subtotal AS subtotal,
                       vb.tax_amount AS taxAmount,
                       vb.total_amount AS totalAmount
                FROM vendor_bills vb
                JOIN vendors v ON v.vendor_id = vb.vendor_id
                WHERE vb.shop_id = ?
                  AND (? IS NULL OR vb.bill_date >= ?)
                  AND (? IS NULL OR vb.bill_date <= ?)
                ORDER BY vb.bill_date DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendor_bills vb
                WHERE vb.shop_id = ?
                  AND (? IS NULL OR vb.bill_date >= ?)
                  AND (? IS NULL OR vb.bill_date <= ?)
                """;
        
        List<Object> paramsList = List.of(
                reports.engines().engine().config().shopId(),
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPPurchasesDR");
    }
}
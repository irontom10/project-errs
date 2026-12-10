package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Purchase Order report: legacy rptAPPurchaseOrder.
 * Purchase order detail with lines.
 */
@Component
public class ApPurchaseOrderReport implements ReportFamily {

    private final ReportService reports;

    public ApPurchaseOrderReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-po";
    }

    @Override
    public String reportName() {
        return "AP Purchase Order";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("poNumber", "PO #"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.date("expectedAt", "Expected"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.money("total", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT po.po_number AS poNumber,
                       v.name AS vendorName,
                       po.expected_at AS expectedAt,
                       po.status,
                       COALESCE(SUM(pol.line_total), 0) AS total
                FROM purchase_orders po
                JOIN vendors v ON v.vendor_id = po.vendor_id
                LEFT JOIN purchase_order_lines pol ON pol.purchase_order_id = po.purchase_order_id
                WHERE po.shop_id = ?
                GROUP BY po.purchase_order_id
                ORDER BY po.expected_at DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM purchase_orders po
                WHERE po.shop_id = ?
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPPurchaseOrder");
    }
}
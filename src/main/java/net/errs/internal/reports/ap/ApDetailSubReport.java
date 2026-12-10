package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Detail Sub report: legacy rptAPDetailSub.
 * AP detail subreport variant.
 */
@Component
public class ApDetailSubReport implements ReportFamily {

    private final ReportService reports;

    public ApDetailSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-detail-sub";
    }

    @Override
    public String reportName() {
        return "AP Detail Sub";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.text("billNumber", "Bill #"),
                ReportService.Column.date("dueDate", "Due Date"),
                ReportService.Column.money("balance", "Balance"),
                ReportService.Column.text("status", "Status")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.name AS vendorName,
                       vb.vendor_invoice_number AS billNumber,
                       vb.due_date AS dueDate,
                       vb.total_amount - COALESCE(SUM(
                           SELECT SUM(amount) FROM vendor_payment_allocations 
                           WHERE vendor_bill_id = vb.vendor_bill_id
                       ), 0) AS balance,
                       vb.status
                FROM vendor_bills vb
                JOIN vendors v ON v.vendor_id = vb.vendor_id
                WHERE vb.shop_id = ?
                GROUP BY vb.vendor_bill_id
                HAVING balance > 0
                ORDER BY vb.due_date
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendor_bills vb
                WHERE vb.shop_id = ?
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPDetailSub");
    }
}
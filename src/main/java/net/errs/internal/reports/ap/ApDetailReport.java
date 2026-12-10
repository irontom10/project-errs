package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Detail report: legacy rptAPDetail + rptAPDetailSub.
 * Lists vendor bills with payment status.
 */
@Component
public class ApDetailReport implements ReportFamily {

    private final ReportService reports;

    public ApDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-detail";
    }

    @Override
    public String reportName() {
        return "AP Detail";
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
                ReportService.Column.date("billDate", "Bill Date"),
                ReportService.Column.money("billTotal", "Bill Total"),
                ReportService.Column.money("paidAmount", "Paid"),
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
                       vb.bill_date AS billDate,
                       vb.total_amount AS billTotal,
                       COALESCE(SUM(vpalloc.amount), 0) AS paidAmount,
                       vb.total_amount - COALESCE(SUM(vpalloc.amount), 0) AS balance,
                       vb.status
                FROM vendor_bills vb
                JOIN vendors v ON v.vendor_id = vb.vendor_id
                LEFT JOIN vendor_payment_allocations vpalloc 
                    ON vpalloc.vendor_bill_id = vb.vendor_bill_id
                WHERE vb.shop_id = ?
                GROUP BY vb.vendor_bill_id
                ORDER BY vb.bill_date DESC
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
        return List.of("rptAPDetail", "rptAPDetailSub");
    }
}
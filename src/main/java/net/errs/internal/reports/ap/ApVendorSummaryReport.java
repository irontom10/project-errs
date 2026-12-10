package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Vendor Summary report: legacy rptAPVendorSummary.
 * Vendor activity summary with totals.
 */
@Component
public class ApVendorSummaryReport implements ReportFamily {

    private final ReportService reports;

    public ApVendorSummaryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-vendor-summary";
    }

    @Override
    public String reportName() {
        return "AP Vendor Summary";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.number("billCount", "Bill Count"),
                ReportService.Column.money("totalBills", "Total Bills"),
                ReportService.Column.money("totalPaid", "Total Paid"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.name AS vendorName,
                       COUNT(vb.vendor_bill_id) AS billCount,
                       COALESCE(SUM(vb.total_amount), 0) AS totalBills,
                       COALESCE(SUM(vp.amount), 0) AS totalPaid,
                       COALESCE(SUM(vb.total_amount), 0) - 
                           COALESCE(SUM(vp.amount), 0) AS balance
                FROM vendors v
                LEFT JOIN vendor_bills vb ON vb.vendor_id = v.vendor_id
                    AND (? IS NULL OR vb.bill_date >= ?)
                    AND (? IS NULL OR vb.bill_date <= ?)
                LEFT JOIN vendor_payments vp ON vp.vendor_id = v.vendor_id
                    AND (? IS NULL OR vp.paid_at >= ?)
                    AND (? IS NULL OR vp.paid_at <= ?)
                WHERE v.active = TRUE
                GROUP BY v.vendor_id
                ORDER BY v.name
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendors v
                WHERE v.active = TRUE
                """;
        
        List<Object> paramsList = List.of(
                params.from(), params.from(),
                params.to(), params.to(),
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPVendorSummary");
    }
}
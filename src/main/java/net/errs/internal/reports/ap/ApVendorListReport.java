package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Vendor List report: legacy rptAPVendorList.
 * Lists all vendors with open balances.
 */
@Component
public class ApVendorListReport implements ReportFamily {

    private final ReportService reports;

    public ApVendorListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-vendor-list";
    }

    @Override
    public String reportName() {
        return "AP Vendor List";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorCode", "Code"),
                ReportService.Column.text("vendorName", "Name"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.money("totalBills", "Total Bills"),
                ReportService.Column.money("totalPaid", "Total Paid"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.vendor_code AS vendorCode,
                       v.name AS vendorName,
                       COALESCE(v.phone, '') AS phone,
                       COALESCE(SUM(vb.total_amount), 0) AS totalBills,
                       COALESCE(SUM(vp.amount), 0) AS totalPaid,
                       COALESCE(SUM(vb.total_amount), 0) - 
                           COALESCE(SUM(vp.amount), 0) AS balance
                FROM vendors v
                LEFT JOIN vendor_bills vb ON vb.vendor_id = v.vendor_id
                LEFT JOIN vendor_payments vp ON vp.vendor_id = v.vendor_id
                WHERE v.active = TRUE
                GROUP BY v.vendor_id
                HAVING balance != 0
                ORDER BY v.name
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendors v
                WHERE v.active = TRUE
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPVendorList");
    }
}
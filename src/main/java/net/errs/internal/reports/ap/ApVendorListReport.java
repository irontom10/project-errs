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

        long shopId = reports.engines().engine().config().shopId();

        // Scalar subqueries (no bill x payment fan-out); shop isolation via
        // vendor_bills/vendor_payments shop_id (vendors is global). Base and
        // count share the same 2-param list (framework convention).
        String baseQuery = """
                SELECT t.vendorCode, t.vendorName, t.phone,
                       t.totalBills, t.totalPaid,
                       t.totalBills - t.totalPaid AS balance
                FROM (
                    SELECT v.vendor_code AS vendorCode,
                           v.name AS vendorName,
                           COALESCE(v.phone, '') AS phone,
                           (SELECT COALESCE(SUM(vb.total_amount), 0)
                              FROM vendor_bills vb
                             WHERE vb.vendor_id = v.vendor_id
                               AND vb.shop_id = ?) AS totalBills,
                           (SELECT COALESCE(SUM(vp.amount), 0)
                              FROM vendor_payments vp
                             WHERE vp.vendor_id = v.vendor_id
                               AND vp.shop_id = ?) AS totalPaid
                    FROM vendors v
                    WHERE v.active = TRUE
                ) t
                WHERE t.totalBills - t.totalPaid != 0
                ORDER BY t.vendorName
                """;

        String countQuery = """
                SELECT COUNT(*)
                FROM (
                    SELECT v.vendor_id,
                           (SELECT COALESCE(SUM(vb.total_amount), 0)
                              FROM vendor_bills vb
                             WHERE vb.vendor_id = v.vendor_id
                               AND vb.shop_id = ?) AS totalBills,
                           (SELECT COALESCE(SUM(vp.amount), 0)
                              FROM vendor_payments vp
                             WHERE vp.vendor_id = v.vendor_id
                               AND vp.shop_id = ?) AS totalPaid
                    FROM vendors v
                    WHERE v.active = TRUE
                ) t
                WHERE t.totalBills - t.totalPaid != 0
                """;

        List<Object> args = List.of(shopId, shopId);

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPVendorList");
    }
}
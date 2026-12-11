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

        long shopId = reports.engines().engine().config().shopId();

        // Build the per-vendor inner select and its args together so the
        // placeholder count always matches (scalar subqueries — no bill x
        // payment fan-out). Base and count reuse the same inner + args.
        List<Object> args = new java.util.ArrayList<>();
        StringBuilder inner = new StringBuilder();
        inner.append("SELECT v.name AS vendorName,");

        inner.append(" (SELECT COUNT(*) FROM vendor_bills vb"
                + " WHERE vb.vendor_id = v.vendor_id AND vb.shop_id = ?");
        args.add(shopId);
        if (params.from() != null) {
            inner.append(" AND vb.bill_date >= ?");
            args.add(java.sql.Date.valueOf(params.from()));
        }
        if (params.to() != null) {
            inner.append(" AND vb.bill_date <= ?");
            args.add(java.sql.Date.valueOf(params.to()));
        }
        inner.append(") AS billCount,");

        inner.append(" (SELECT COALESCE(SUM(vb.total_amount), 0)"
                + " FROM vendor_bills vb"
                + " WHERE vb.vendor_id = v.vendor_id AND vb.shop_id = ?");
        args.add(shopId);
        if (params.from() != null) {
            inner.append(" AND vb.bill_date >= ?");
            args.add(java.sql.Date.valueOf(params.from()));
        }
        if (params.to() != null) {
            inner.append(" AND vb.bill_date <= ?");
            args.add(java.sql.Date.valueOf(params.to()));
        }
        inner.append(") AS totalBills,");

        inner.append(" (SELECT COALESCE(SUM(vp.amount), 0)"
                + " FROM vendor_payments vp"
                + " WHERE vp.vendor_id = v.vendor_id AND vp.shop_id = ?");
        args.add(shopId);
        if (params.from() != null) {
            inner.append(" AND vp.paid_at >= ?");
            args.add(java.sql.Date.valueOf(params.from()));
        }
        if (params.to() != null) {
            inner.append(" AND vp.paid_at <= ?");
            args.add(java.sql.Date.valueOf(params.to()));
        }
        inner.append(") AS totalPaid");

        inner.append(" FROM vendors v WHERE v.active = TRUE");

        String baseQuery = "SELECT x.vendorName, x.billCount, x.totalBills,"
                + " x.totalPaid, x.totalBills - x.totalPaid AS balance FROM ("
                + inner + ") x ORDER BY x.vendorName";
        String countQuery = "SELECT COUNT(*) FROM (" + inner + ") x";

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPVendorSummary");
    }
}
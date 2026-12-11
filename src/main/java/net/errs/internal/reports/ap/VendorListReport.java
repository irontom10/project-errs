package net.errs.internal.reports.ap;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Vendor List report: legacy rptVendorList (AP category) — the vendor
 * master list with shop-scoped AP activity: bill count, billed total,
 * paid total and open balance.
 *
 * <p>Filters: {@code q} (name/code/contact search), {@code active}
 * (0/1; non-integer rejected).
 *
 * <p>Shop isolation: {@code vendors} is a global table (no shop_id
 * column), so the row set is the full vendor master; all money
 * aggregates are scoped by {@code vendor_bills.shop_id} /
 * {@code vendor_payments.shop_id} of the running shop.
 */
@Component
public class VendorListReport implements ReportFamily {

    private final ReportService reports;

    public VendorListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "vendor-list";
    }

    @Override
    public String reportName() {
        return "Vendor List";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorCode", "Code"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.text("contactName", "Contact"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.text("email", "Email"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("region", "State"),
                ReportService.Column.text("zip", "ZIP"),
                ReportService.Column.number("active", "Active"),
                ReportService.Column.number("billCount", "Bills"),
                ReportService.Column.money("billedTotal", "Billed"),
                ReportService.Column.money("paidTotal", "Paid"),
                ReportService.Column.money("balance", "Balance"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order matches SQL text order: the three shop-scoped
        // aggregate subqueries (billCount, billedTotal, paidTotal),
        // then the outer q search, then the active filter.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        String q = params.filters().get("q") == null
                ? null : params.filters().get("q").toString();
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (v.name LIKE ?")
                    .append(" OR v.vendor_code LIKE ?")
                    .append(" OR v.contact_name LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        Object active = params.filters().get("active");
        if (active != null && !active.toString().isBlank()) {
            int activeVal;
            try {
                activeVal = Integer.parseInt(active.toString().trim());
            } catch (NumberFormatException e) {
                throw new ErrsException.Validation(
                        "invalid integer filter value: " + active);
            }
            args.add(activeVal);
            where.append(" AND v.active = ?");
        }

        String baseQuery = """
                SELECT base.vendorCode, base.vendorName, base.contactName,
                       base.phone, base.email, base.city, base.region,
                       base.zip, base.active, base.billCount,
                       base.billedTotal, base.paidTotal,
                       base.billedTotal - base.paidTotal AS balance
                FROM (
                    SELECT v.vendor_code AS vendorCode,
                           v.name AS vendorName,
                           COALESCE(v.contact_name, '') AS contactName,
                           COALESCE(v.phone, '') AS phone,
                           COALESCE(v.email, '') AS email,
                           COALESCE(v.city, '') AS city,
                           COALESCE(v.region, '') AS region,
                           COALESCE(v.postal_code, '') AS zip,
                           CAST(v.active AS SIGNED) AS active,
                           (SELECT COUNT(*) FROM vendor_bills vb
                             WHERE vb.vendor_id = v.vendor_id
                               AND vb.shop_id = ?) AS billCount,
                           (SELECT COALESCE(SUM(vb.total_amount), 0)
                              FROM vendor_bills vb
                             WHERE vb.vendor_id = v.vendor_id
                               AND vb.shop_id = ?) AS billedTotal,
                           (SELECT COALESCE(SUM(vp.amount), 0)
                              FROM vendor_payments vp
                             WHERE vp.vendor_id = v.vendor_id
                               AND vp.shop_id = ?) AS paidTotal
                      FROM vendors v
                """ + where + " " + """
                ) base
                ORDER BY base.vendorName
                """;

        return reports.executeReport(baseQuery,
                "SELECT COUNT(*) FROM (" + baseQuery + ") report_count",
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptVendorList");
    }
}

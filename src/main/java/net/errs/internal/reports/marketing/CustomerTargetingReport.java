package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Targeting report: legacy rptCustNotWithin + rptCustWithin.
 * Customers within/outside date range for marketing campaigns.
 */
@Component
public class CustomerTargetingReport implements ReportFamily {

    private final ReportService reports;

    public CustomerTargetingReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cust-targeting";
    }

    @Override
    public String reportName() {
        return "Customer Targeting";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.text("email", "Email"),
                ReportService.Column.date("lastService", "Last Service")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        // mode=within (default): customers whose last service falls in the
        //   range (legacy rptCustWithin). mode=notwithin: "Customers Not
        //   Seen Within" (legacy rptCustNotWithin, corpus qryCustNotWithin
        //   label + NotSeen property) — last service outside the range or
        //   never served.
        String mode = "within";
        Object modeFilter = params.filters().get("mode");
        if (modeFilter != null && !modeFilter.toString().isBlank()) {
            mode = modeFilter.toString().trim();
            if (!mode.equals("within") && !mode.equals("notwithin")) {
                throw new net.errs.engine.ErrsException.Validation(
                        "invalid filter value: " + modeFilter);
            }
        }

        // Build HAVING conditions and args together so base and count
        // queries always carry matching placeholder counts. The shared
        // FROM carries the shop-scoped work_orders join first (the
        // placeholder precedes any HAVING placeholder), so shopId is
        // the first arg. work_orders is shop-owned: lastService is the
        // customer's last service at this shop (customers is a global
        // table; the campaign list itself spans shops by design).
        List<Object> args = new java.util.ArrayList<>();
        args.add(reports.engines().engine().config().shopId());
        List<String> conds = new java.util.ArrayList<>();
        if (mode.equals("within")) {
            if (params.from() != null) {
                conds.add("MAX(w.created_at) >= ?");
                args.add(java.sql.Date.valueOf(params.from()));
            }
            if (params.to() != null) {
                conds.add("MAX(w.created_at) < ?");
                args.add(java.sql.Date.valueOf(params.to().plusDays(1)));
            }
            if (conds.isEmpty()) {
                conds.add("MAX(w.created_at) IS NOT NULL");
            }
        } else {
            conds.add("MAX(w.created_at) IS NULL");
            if (params.from() != null) {
                conds.add("MAX(w.created_at) < ?");
                args.add(java.sql.Date.valueOf(params.from()));
            }
            if (params.to() != null) {
                conds.add("MAX(w.created_at) >= ?");
                args.add(java.sql.Date.valueOf(params.to().plusDays(1)));
            }
        }
        String having = " HAVING " + String.join(mode.equals("within") ? " AND " : " OR ", conds);

        String from = "FROM customers c"
                + " LEFT JOIN work_orders w ON w.customer_id = c.customer_id"
                + " AND w.shop_id = ?"
                + " WHERE c.deleted_at IS NULL"
                + " GROUP BY c.customer_id";

        String baseQuery = "SELECT c.customer_id AS customerId,"
                + " COALESCE(c.company_name, '') AS companyName,"
                + " COALESCE(c.first_name, '') AS firstName,"
                + " COALESCE(c.last_name, '') AS lastName,"
                + " (SELECT COALESCE(cc.email, '') FROM customer_contacts cc"
                + "   WHERE cc.customer_id = c.customer_id LIMIT 1) AS email,"
                + " MAX(w.created_at) AS lastService"
                + " " + from + having
                + " ORDER BY c.company_name, c.last_name, c.customer_id";

        String countQuery = "SELECT COUNT(*) FROM (SELECT c.customer_id"
                + " " + from + having + ") t";

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustNotWithin", "rptCustWithin");
    }
}
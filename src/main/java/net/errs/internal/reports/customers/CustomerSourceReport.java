package net.errs.internal.reports.customers;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Source report: legacy rptCustSource.
 * Customers grouped by source (referral, ad, etc.).
 *
 * <p>Schema mapping (resolved): the legacy grouping key
 * tblCustomers.SourceID (fk tblSourceofCustomer.SourceOfCustomer —
 * the "Customer Source" dropdown maintained by frmCustomerSource)
 * migrated via customer-source-type-migration-006 to
 * {@code customers.customer_source} (HIST backfill: 1 of 596 linked
 * customers carries a source — "Catalog"; legacy SourceID 0/empty means
 * unset and is excluded from the grouping, matching rptCustSource
 * semantics). Earlier revisions grouped by customer_kind as a
 * placeholder while the column was missing. See also cust-type, which
 * maps the legacy TypeID the same way.
 *
 * <p>totalSpent is the customer's issued/paid invoice total for the
 * running shop (invoices.shop_id; scalar subquery per customer — no
 * work-order x invoice fan-out, see ArCustomerListReport for the
 * canonical pattern). customers is a global table (no shop_id —
 * verified against errs_db_2), so the grouping itself spans all
 * customers; the spend figures are shop-scoped.
 *
 * <p>{@code q} filter: numeric matches customer_id, otherwise a
 * company/first/last name LIKE search. Base and count queries share
 * one parameter list via the count-of-derived-table convention.
 */
@Component
public class CustomerSourceReport implements ReportFamily {

    private final ReportService reports;

    public CustomerSourceReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cust-source";
    }

    @Override
    public String reportName() {
        return "Customer Source";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("source", "Source"),
                ReportService.Column.number("customerCount", "Customer Count"),
                ReportService.Column.money("totalSpent", "Total Spent")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder extra = new StringBuilder();
        Object q = params.filters().get("q");
        String qs = q == null ? null : q.toString().trim();
        if (qs != null && !qs.isEmpty()) {
            Long customerId = tryLong(qs);
            if (customerId != null) {
                args.add(customerId);
                extra.append(" AND c.customer_id = ?");
            } else {
                String like = "%" + qs + "%";
                args.add(like);
                args.add(like);
                args.add(like);
                extra.append(" AND (COALESCE(c.company_name, '') LIKE ?"
                        + " OR COALESCE(c.first_name, '') LIKE ?"
                        + " OR COALESCE(c.last_name, '') LIKE ?)");
            }
        }
        // Legacy frmCustomerReports "Customer Source of" dropdown pick:
        // exact source equality (the dialog combo always carries a
        // value; the family's own view page keeps the q-only shape).
        Object sourcePick = params.filters().get("source");
        String sv = sourcePick == null ? null
                : sourcePick.toString().trim();
        if (sv != null && !sv.isEmpty()) {
            args.add(sv);
            extra.append(" AND c.customer_source = ?");
        }

        String baseQuery = """
                SELECT t.customerSource AS source,
                       COUNT(*) AS customerCount,
                       COALESCE(SUM(t.totalSpent), 0) AS totalSpent
                FROM (
                    SELECT c.customer_source AS customerSource,
                           (SELECT COALESCE(SUM(i.total_amount), 0)
                              FROM invoices i
                             WHERE i.customer_id = c.customer_id
                               AND i.shop_id = ?
                               AND i.status IN ('issued', 'paid'))
                               AS totalSpent
                    FROM customers c
                    WHERE c.deleted_at IS NULL
                      AND c.customer_source IS NOT NULL
                      AND c.customer_source <> ''""" + extra + """
                ) t
                GROUP BY t.customerSource
                ORDER BY customerCount DESC, source
                """;

        return reports.executeReport(baseQuery,
                "SELECT COUNT(*) FROM (" + baseQuery + ") report_count",
                args, params, columns());
    }

    private static Long tryLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustSource");
    }
}
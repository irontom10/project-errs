package net.errs.internal.reports.customers;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Type report: legacy rptCustType.
 * Customers grouped by type (retail, commercial, etc.).
 *
 * <p>Schema mapping (resolved): the legacy tblCustomers.TypeID
 * (fk tblCustomerTypes.TypeDesc — the "Customer Type" dropdown
 * maintained by frmCustomerTypes) migrated via
 * customer-source-type-migration-006 to {@code customers.customer_type}
 * (HIST backfill: all 596 linked customers carry a type — Retail 587,
 * Charge Account 7, Commercial 1, Wholesale 1). This family groups by
 * the real type; earlier revisions grouped by customer_kind
 * ('person'/'business') as a placeholder while the column was missing.
 * profit-cust-list keeps its customer_kind commercial-audience mapping
 * (different semantic).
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
public class CustomerTypeReport implements ReportFamily {

    private final ReportService reports;

    public CustomerTypeReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cust-type";
    }

    @Override
    public String reportName() {
        return "Customer Type";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerType", "Type"),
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
        // Legacy frmCustomerReports "Customer Type Of" dropdown pick:
        // exact type equality (the dialog combo always carries a
        // value; the family's own view page keeps the q-only shape).
        Object typePick = params.filters().get("type");
        String tv = typePick == null ? null
                : typePick.toString().trim();
        if (tv != null && !tv.isEmpty()) {
            args.add(tv);
            extra.append(" AND c.customer_type = ?");
        }

        String baseQuery = """
                SELECT t.customerType AS customerType,
                       COUNT(*) AS customerCount,
                       COALESCE(SUM(t.totalSpent), 0) AS totalSpent
                FROM (
                    SELECT c.customer_type AS customerType,
                           (SELECT COALESCE(SUM(i.total_amount), 0)
                              FROM invoices i
                             WHERE i.customer_id = c.customer_id
                               AND i.shop_id = ?
                               AND i.status IN ('issued', 'paid'))
                               AS totalSpent
                    FROM customers c
                    WHERE c.deleted_at IS NULL
                      AND c.customer_type IS NOT NULL
                      AND c.customer_type <> ''""" + extra + """
                ) t
                GROUP BY t.customerType
                ORDER BY customerCount DESC, customerType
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
        return List.of("rptCustType");
    }
}
package net.errs.internal.reports.vehicle;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * New Customers report: legacy rptNewCust (qryNewCust — the Marketing
 * postcard feed of recently-acquired customers: name, company,
 * address, phones, CustSince).
 *
 * <p>The parameter date range filters customer-since
 * ({@code customers.customer_since}, falling back to the row creation
 * date when the historical import left it NULL). Optional {@code q}
 * search over name/company.
 *
 * <p>Shop isolation: {@code customers} is a global table with no
 * shop_id column (nor do customer_addresses/customer_contacts), so
 * the period window is the only scope — documented schema gap.
 */
@Component
public class NewCustReport implements ReportFamily {

    private final ReportService reports;

    public NewCustReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "new-cust";
    }

    @Override
    public String reportName() {
        return "New Customers";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("address", "Address"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("region", "State"),
                ReportService.Column.text("zip", "ZIP"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.date("customerSince", "Customer Since"));
    }

    private static final String SINCE_EXPR =
            "COALESCE(c.customer_since, DATE(c.created_at))";

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        // Parameter order matches SQL text order: date range, then q.
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE c.deleted_at IS NULL");
        where.append(VehSql.dateRange(SINCE_EXPR,
                params.from(), params.to(), args));
        where.append(VehSql.searchClauseAny(
                new String[] {"c.company_name", "c.first_name",
                        "c.last_name"},
                VehSql.str(params.filters().get("q")), args));

        String baseQuery = """
                SELECT
                """ + VehSql.customerName("c") + """
                           AS customerName,
                       COALESCE(c.company_name, '') AS companyName,
                """ + VehSql.billingAddress("c", "address_line1") + """
                           AS address,
                """ + VehSql.billingAddress("c", "city") + """
                           AS city,
                """ + VehSql.billingAddress("c", "region") + """
                           AS region,
                """ + VehSql.billingAddress("c", "postal_code") + """
                           AS zip,
                """ + VehSql.primaryPhone("c") + """
                           AS phone,
                """ + SINCE_EXPR + """
                           AS customerSince
                  FROM customers c
                """ + where + " " + """
                ORDER BY customerSince DESC, customerName
                """;

        return reports.executeReport(baseQuery, VehSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptNewCust");
    }
}

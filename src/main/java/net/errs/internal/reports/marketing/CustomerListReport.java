package net.errs.internal.reports.marketing;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer List report: legacy rptCustomersSub + variants (Sub, Sub3,
 * Alt, Alt3, Custom, CustomAlt).
 * Lists customers with contact information.
 *
 * <p>Fix notes (live audit): the previous SQL joined
 * {@code customer_addresses} on {@code ca.is_primary} — that column
 * does not exist there ("Unknown column 'ca.is_primary' in 'ON'";
 * is_primary lives on customer_contacts only). The joins now pick one
 * primary contact and one primary (billing-preferred) address per
 * customer via MktSql.primaryContactAddressJoins, so every customer
 * yields exactly one row — the old all-contacts x all-addresses join
 * fanned out and disagreed with the customer count query.
 *
 * <p>{@code q} filter: numeric matches customer_id, otherwise a
 * company/first/last name LIKE search (MktSql.customerFilter).
 * customers is a global table (no shop_id — verified against
 * errs_db_2): this campaign mailing list spans all customers by
 * design. Base and count queries share one parameter list via
 * MktSql.countOf.
 */
@Component
public class CustomerListReport implements ReportFamily {

    private final ReportService reports;

    public CustomerListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-list";
    }

    @Override
    public String reportName() {
        return "Customer List";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.text("email", "Email"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("address", "Address"),
                ReportService.Column.text("region", "State"),
                ReportService.Column.text("postal", "ZIP")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        String baseQuery = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       COALESCE(c.first_name, '') AS firstName,
                       COALESCE(c.last_name, '') AS lastName,
                       COALESCE(cc.phone, '') AS phone,
                       COALESCE(cc.email, '') AS email,
                       COALESCE(ca.city, '') AS city,
                       TRIM(CONCAT_WS(' ', ca.address_line1, ca.address_line2)) AS address,
                       COALESCE(ca.region, '') AS region,
                       COALESCE(ca.postal_code, '') AS postal
                FROM customers c
                """
                + MktSql.primaryContactAddressJoins() + """

                WHERE c.deleted_at IS NULL"""
                + MktSql.customerFilter("c", params.filters().get("q"),
                        args) + """

                ORDER BY c.company_name, c.last_name, c.customer_id
                """;

        return reports.executeReport(baseQuery, MktSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomersSub", "rptCustomersSub3",
                "rptCustomerSubAlt", "rptCustomerSubAlt3",
                "rptCustomerSubCustom", "rptCustomerSubCustomAlt");
    }
}
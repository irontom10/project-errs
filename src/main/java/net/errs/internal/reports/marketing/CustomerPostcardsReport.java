package net.errs.internal.reports.marketing;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Postcards report: legacy rptCustomerPostCards4167 +
 * rptCustomerPostcards5389.
 * Postcard-sized customer lists for mail campaigns.
 *
 * <p>Fix notes (live audit): the previous SQL joined
 * {@code customer_addresses} on {@code ca.is_primary} — that column
 * does not exist there ("Unknown column 'ca.is_primary' in 'ON'";
 * is_primary lives on customer_contacts only). The address join now
 * picks one address per customer via
 * MktSql.primaryContactAddressJoins: billing-preferred
 * (address_kind 'billing'), oldest address_id as the deterministic
 * fallback — the closest faithful equivalent of a primary mailing
 * address, since customer_addresses has no primary flag. One row per
 * customer, matching the count query.
 *
 * <p>{@code q} filter: numeric matches customer_id, otherwise a
 * company/first/last name LIKE search (MktSql.customerFilter).
 * customers is a global table (no shop_id — verified against
 * errs_db_2): this campaign postcard run spans all customers by
 * design. Legacy label-size (4167) variants are consolidated into
 * this fixed column set (matrix: "label size 4167; size variants
 * consolidated"). Base and count queries share one parameter list via
 * MktSql.countOf.
 */
@Component
public class CustomerPostcardsReport implements ReportFamily {

    private final ReportService reports;

    public CustomerPostcardsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "marketing-postcards";
    }

    @Override
    public String reportName() {
        return "Customer Postcards";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("firstName", "First"),
                ReportService.Column.text("lastName", "Last"),
                ReportService.Column.text("address1", "Address"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("region", "Region"),
                ReportService.Column.text("postalCode", "Postal")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        String baseQuery = """
                SELECT COALESCE(c.company_name, '') AS companyName,
                       COALESCE(c.first_name, '') AS firstName,
                       COALESCE(c.last_name, '') AS lastName,
                       COALESCE(ca.address_line1, '') AS address1,
                       COALESCE(ca.city, '') AS city,
                       COALESCE(ca.region, '') AS region,
                       COALESCE(ca.postal_code, '') AS postalCode
                FROM customers c
                """
                + MktSql.primaryContactAddressJoins() + """

                WHERE c.deleted_at IS NULL"""
                + MktSql.customerFilter("c", params.filters().get("q"),
                        args) + """

                ORDER BY c.last_name, c.first_name
                """;

        return reports.executeReport(baseQuery, MktSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomerPostCards4167",
                "rptCustomerPostcards5389");
    }
}
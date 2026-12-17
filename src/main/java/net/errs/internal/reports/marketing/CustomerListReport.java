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
        return "Complete Customer List";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        // kb/16 rep_cust_completelist: the legacy print column set is
        // the contract for view, print, JSON and CSV alike.
        return List.of(
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("name", "Name"),
                ReportService.Column.text("sponsor", "Sponsor"),
                ReportService.Column.text("address", "Address"),
                ReportService.Column.text("cityStateZip",
                        "City,State,Zip Code"),
                ReportService.Column.text("home", "Home"),
                ReportService.Column.text("office", "Office"),
                ReportService.Column.date("since", "Since")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        // Legacy column mapping (kb/16):
        //   Name    = primary contact name, falling back to the
        //             composed customer name (legacy repeats the
        //             company when no contact exists);
        //   Sponsor = customers.customer_source, the migrated
        //             SourceOfCustomer name; unmigrated numeric
        //             SourceIDs ("0"/"2") read as unset, matching
        //             rptCustSource semantics;
        //   Home    = primary contact phone;
        //   Office  = first non-primary contact phone (no other
        //             office-phone field exists in the schema);
        //   Since   = customers.customer_since.
        String baseQuery = """
                SELECT COALESCE(c.company_name, '') AS companyName,
                       COALESCE(NULLIF(TRIM(cc.name), ''),
                           TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                               COALESCE(c.first_name, ''), ' ',
                               COALESCE(c.last_name, '')))) AS name,
                       CASE WHEN c.customer_source REGEXP '^[0-9]+$'
                            THEN ''
                            ELSE COALESCE(c.customer_source, '')
                       END AS sponsor,
                       TRIM(CONCAT_WS(' ', ca.address_line1,
                                      ca.address_line2)) AS address,
                       TRIM(CONCAT_WS(', ',
                               NULLIF(ca.city, ''),
                               NULLIF(ca.region, ''),
                               NULLIF(ca.postal_code, '')))
                           AS cityStateZip,
                       COALESCE(cc.phone, '') AS home,
                       COALESCE(co.phone, '') AS office,
                       c.customer_since AS since
                FROM customers c
                """
                + MktSql.primaryContactAddressJoins() + """
                LEFT JOIN customer_contacts co ON co.contact_id = (
                    SELECT p.contact_id FROM customer_contacts p
                     WHERE p.customer_id = c.customer_id
                       AND p.contact_id <> COALESCE(
                           (SELECT q.contact_id FROM customer_contacts q
                             WHERE q.customer_id = c.customer_id
                             ORDER BY q.is_primary DESC,
                                      q.contact_id ASC
                             LIMIT 1), -1)
                     ORDER BY p.is_primary DESC, p.contact_id ASC
                     LIMIT 1)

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
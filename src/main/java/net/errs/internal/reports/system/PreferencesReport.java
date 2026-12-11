package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Preferences report: legacy rptPreferences and rptPreferences1
 * (report matrix rows, System category; matrix notes "report
 * preferences" / "variant consolidated", no data tables listed).
 *
 * <p>The legacy reports displayed the shop's stored preferences. The
 * errs_db_2 schema has NO preferences table (verified with SHOW
 * TABLES/DESCRIBE); the running shop's settings live in {@code shops}
 * (the System module's shop settings). This family therefore lists the
 * running shop's preference values as a single row of key columns, and
 * the two legacy names are consolidated onto it (rptPreferences1 was
 * the legacy variant). Shop isolation: shops.shop_id is the primary
 * key of the single row read.
 */
@Component
public class PreferencesReport implements ReportFamily {

    private final ReportService reports;

    public PreferencesReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "preferences";
    }

    @Override
    public String reportName() {
        return "Preferences";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("shopName", "Shop Name"),
                ReportService.Column.text("addressLine1", "Address 1"),
                ReportService.Column.text("addressLine2", "Address 2"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("region", "State"),
                ReportService.Column.text("postalCode", "Postal Code"),
                ReportService.Column.text("countryCode", "Country"),
                ReportService.Column.text("currencyCode", "Currency"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.number("active", "Active"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        String baseQuery = """
                SELECT s.name AS shopName,
                       COALESCE(s.address_line1, '') AS addressLine1,
                       COALESCE(s.address_line2, '') AS addressLine2,
                       COALESCE(s.city, '') AS city,
                       COALESCE(s.region, '') AS region,
                       COALESCE(s.postal_code, '') AS postalCode,
                       s.country_code AS countryCode,
                       s.currency_code AS currencyCode,
                       COALESCE(s.phone, '') AS phone,
                       s.active AS active
                FROM shops s
                WHERE s.shop_id = ?
                """;

        return reports.executeReport(baseQuery, SysSql.countOf(baseQuery),
                List.of(shopId), params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPreferences", "rptPreferences1");
    }
}
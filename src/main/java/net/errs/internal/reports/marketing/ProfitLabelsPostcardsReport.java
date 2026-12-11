package net.errs.internal.reports.marketing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Profit Producer Labels/Postcards report: consolidates all 12 legacy
 * Profit Producer layout variants under the single matrix ERRS id
 * {@code profit-labels-postcards} (matrix route summary counts 12
 * legacy objects for this route):
 *
 * <ul>
 *   <li>labels: rptProfitLabels4145/5160/5163,
 *       rptProfitLLabels4145/5160/5163</li>
 *   <li>postcards: rptProfitPostcards4167/4169/5389,
 *       rptProfitLPostcards4167/4169/5389</li>
 * </ul>
 *
 * <p>The numeric suffixes (4145/5160/5163 label sheets, 4167/4169/5389
 * postcard cards) are Avery-style LAYOUT parameters, not data
 * variants: the {@code format} filter selects one (default 4145);
 * anything else raises Validation (400). The layout kind (label vs
 * postcard) is derived from the format and exposed in the result
 * metadata. The Com/L prefix is the campaign audience: {@code segment}
 * filter (all/com/labor) with the same documented mapping as the
 * profit customer list family (com = business customers per the matrix;
 * L/labor = completed-WO labor revenue targeting — legacy L semantics
 * are not recoverable from the corpus beyond "L variant").
 *
 * <p>Audience: customers of the running shop with at least one
 * completed work order in the date range, with their preferred mailing
 * address (billing preferred, else earliest address) and the vehicle
 * from their latest completed work order ({@code assets} — vehicles
 * are assets in errs_db_2; the shop-scoped link is wo.asset_id).
 * customers/assets are global tables (no shop_id — verified against
 * errs_db_2); shop isolation comes from the shop-scoped completed-WO
 * aggregation every audience row joins through.
 */
@Component
public class ProfitLabelsPostcardsReport implements ReportFamily {

    private static final String[] LABEL_FORMATS =
            {"4145", "5160", "5163"};
    private static final String[] POSTCARD_FORMATS =
            {"4167", "4169", "5389"};

    private final ReportService reports;

    public ProfitLabelsPostcardsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "profit-labels-postcards";
    }

    @Override
    public String reportName() {
        return "Profit Producer Labels/Postcards";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "Customer ID"),
                ReportService.Column.text("customerName", "Customer Name"),
                ReportService.Column.text("addressLine1", "Address 1"),
                ReportService.Column.text("addressLine2", "Address 2"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("region", "State"),
                ReportService.Column.text("postalCode", "Postal Code"),
                ReportService.Column.number("vehicleYear", "Vehicle Year"),
                ReportService.Column.text("vehicleMake", "Vehicle Make"),
                ReportService.Column.text("vehicleModel", "Vehicle Model"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String[] allFormats = new String[
                LABEL_FORMATS.length + POSTCARD_FORMATS.length];
        System.arraycopy(LABEL_FORMATS, 0, allFormats, 0,
                LABEL_FORMATS.length);
        System.arraycopy(POSTCARD_FORMATS, 0, allFormats,
                LABEL_FORMATS.length, POSTCARD_FORMATS.length);
        String format = MktSql.enumFilter(params.filters().get("format"),
                "4145", allFormats);
        String segment = MktSql.enumFilter(params.filters().get("segment"),
                "all", "all", "com", "labor");
        Object q = params.filters().get("q");

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        String vehicleWhere = " WHERE wo2.customer_id = c.customer_id"
                + " AND wo2.shop_id = ?"
                + " AND wo2.completed_at IS NOT NULL"
                + " AND wo2.asset_id IS NOT NULL"
                + MktSql.dateClause("wo2.completed_at",
                        params.from(), params.to(), args);
        args.add(shopId);
        String audienceWhere = " WHERE wo.shop_id = ?"
                + " AND wo.completed_at IS NOT NULL"
                + MktSql.dateClause("wo.completed_at",
                        params.from(), params.to(), args);

        String extra = "";
        if ("com".equals(segment)) {
            extra += " AND c.customer_kind = 'business'";
        } else if ("labor".equals(segment)) {
            extra += " AND COALESCE(w.laborRevenue, 0) > 0";
        }
        String search = "";
        String qs = MktSql.str(q);
        if (qs != null && !qs.isEmpty()) {
            String like = "%" + qs + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            search = " AND (COALESCE(c.company_name, '') LIKE ?"
                    + " OR COALESCE(c.first_name, '') LIKE ?"
                    + " OR COALESCE(c.last_name, '') LIKE ?)";
        }

        String baseQuery = """
                SELECT c.customer_id AS customerId,
                """ + MktSql.customerNameExpr("c") + """
                 AS customerName,
                ca.address_line1 AS addressLine1,
                ca.address_line2 AS addressLine2,
                ca.city AS city,
                ca.region AS region,
                ca.postal_code AS postalCode,
                a.model_year AS vehicleYear,
                a.manufacturer AS vehicleMake,
                a.model AS vehicleModel
                FROM customers c
                JOIN (SELECT wo.customer_id AS cid,
                             COALESCE(SUM(COALESCE(wl.actual_hours,
                                 wl.estimated_hours, 0)
                             * wl.hourly_rate), 0) AS laborRevenue
                      FROM work_orders wo
                      LEFT JOIN work_order_labor wl
                        ON wl.work_order_id = wo.work_order_id"""
                + audienceWhere + "\n" + """
                      GROUP BY wo.customer_id) w
                  ON w.cid = c.customer_id
                LEFT JOIN customer_addresses ca
                  ON ca.address_id = (SELECT ca2.address_id
                      FROM customer_addresses ca2
                      WHERE ca2.customer_id = c.customer_id
                      ORDER BY (ca2.address_kind = 'billing') DESC,
                               ca2.address_id
                      LIMIT 1)
                LEFT JOIN assets a
                  ON a.asset_id = (SELECT wo2.asset_id
                      FROM work_orders wo2""" + vehicleWhere + "\n" + """
                      ORDER BY wo2.completed_at DESC, wo2.work_order_id
                      DESC
                      LIMIT 1)
                WHERE c.deleted_at IS NULL""" + extra + search + """
                
                ORDER BY customerName
                """;

        ReportService.ReportResult result = reports.executeReport(
                baseQuery, MktSql.countOf(baseQuery), args, params,
                columns());

        String layout = isPostcard(format) ? "postcard" : "label";
        Map<String, Object> metadata =
                new LinkedHashMap<>(result.metadata());
        metadata.put("format", format);
        metadata.put("layout", layout);
        return new ReportService.ReportResult(result.rows(),
                result.totals(), result.totalCount(), result.page(),
                result.size(), metadata);
    }

    private static boolean isPostcard(String format) {
        for (String p : POSTCARD_FORMATS) {
            if (p.equals(format)) return true;
        }
        return false;
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of(
                "rptProfitLabels4145", "rptProfitLabels5160",
                "rptProfitLabels5163",
                "rptProfitLLabels4145", "rptProfitLLabels5160",
                "rptProfitLLabels5163",
                "rptProfitPostcards4167", "rptProfitPostcards4169",
                "rptProfitPostcards5389",
                "rptProfitLPostcards4167", "rptProfitLPostcards4169",
                "rptProfitLPostcards5389");
    }
}
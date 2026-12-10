package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Parts BTI report: legacy BTI + rptPartsBTI (consolidated).
 *
 * <p>Per-part stock/sell position: derived on-hand, latest known unit
 * cost, price-level-A retail, extended cost/retail/margin, and open
 * on-order quantity. Filters: fromPart/toPart (part-number range),
 * category (name or code), q (part number / description search).
 */
@Component
public class PartsBtiReport implements ReportFamily {

    private final ReportService reports;

    public PartsBtiReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "parts-bti";
    }

    @Override
    public String reportName() {
        return "Parts BTI";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.text("categoryName", "Category"),
                ReportService.Column.number("onHand", "On Hand"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("retail", "Retail"),
                ReportService.Column.money("extendedCost", "Ext Cost"),
                ReportService.Column.money("extendedRetail", "Ext Retail"),
                ReportService.Column.money("margin", "Margin"),
                ReportService.Column.number("onOrder", "On Order"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order = SQL text order: onHand, lastCost, priceA,
        // onOrder subqueries first, then WHERE predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        String fromPart = InvSql.str(params.filters().get("fromPart"));
        if (fromPart != null && !fromPart.isBlank()) {
            where.append(" AND p.part_number >= ?");
            args.add(fromPart.trim());
        }
        String toPart = InvSql.str(params.filters().get("toPart"));
        if (toPart != null && !toPart.isBlank()) {
            where.append(" AND p.part_number <= ?");
            args.add(toPart.trim());
        }
        String category = InvSql.str(params.filters().get("category"));
        if (category != null && !category.isBlank()) {
            where.append(" AND (pc.name = ? OR pc.category_code = ?)");
            args.add(category.trim());
            args.add(category.trim());
        }
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (p.part_number LIKE ? OR p.description LIKE ?)");
            args.add(like);
            args.add(like);
        }

        String baseQuery = """
                SELECT base.partNumber, base.description, base.categoryName,
                       base.onHand, base.unitCost, base.retail,
                       base.onHand * base.unitCost AS extendedCost,
                       base.onHand * base.retail AS extendedRetail,
                       base.retail - base.unitCost AS margin,
                       base.onOrder
                FROM (
                    SELECT p.part_number AS partNumber, p.description,
                           """ + InvSql.categoryName() + """
AS categoryName,
                           """ + InvSql.onHand("p") + """
AS onHand,
                           COALESCE(""" + InvSql.lastCost("p") + """
                           , 0)
                           AS unitCost,
                           COALESCE(""" + InvSql.priceA("p") + """
                           , 0)
                           AS retail,
                           """ + InvSql.onOrder("p") + """
AS onOrder
                    FROM parts p
                    LEFT JOIN part_categories pc ON pc.category_id = p.category_id
                """ + where + " " + """
                ) base
                ORDER BY base.partNumber
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("BTI", "rptPartsBTI");
    }
}
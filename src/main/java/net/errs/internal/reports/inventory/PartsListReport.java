package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Parts List report: legacy rptPartsListWith + rptPartsListWithOut
 * (consolidated via the {@code mode} filter).
 *
 * <p>Catalog list with shop-scoped derived on-hand and price-level-A
 * retail. Filters: category (group name or code), mode=with (parts IN
 * the group — legacy "With") / mode=without (parts NOT in the group —
 * legacy "WithOut", default with), q (part number/description search).
 */
@Component
public class PartsListReport implements ReportFamily {

    private final ReportService reports;

    public PartsListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "parts-list";
    }

    @Override
    public String reportName() {
        return "Parts List";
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
                ReportService.Column.money("priceA", "Price A"),
                ReportService.Column.number("stockItem", "Stock Item"),
                ReportService.Column.number("active", "Active"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String mode = String.valueOf(
                params.filters().getOrDefault("mode", "with"))
                .trim().toLowerCase();
        String category = InvSql.str(params.filters().get("category"));

        // Parameter order = SQL text order: onHand, priceA subqueries,
        // then WHERE predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (category != null && !category.isBlank()) {
            String cat = category.trim();
            if ("without".equals(mode)) {
                where.append(" AND COALESCE(pc.name, '') <> ?")
                     .append(" AND COALESCE(pc.category_code, '') <> ?");
                args.add(cat);
                args.add(cat);
            } else {
                where.append(" AND (pc.name = ? OR pc.category_code = ?)");
                args.add(cat);
                args.add(cat);
            }
        }
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClauseAny(
                new String[] {"p.part_number", "p.description"}, q, args));

        String baseQuery = """
                SELECT p.part_number AS partNumber,
                       p.description,
                       """ + InvSql.categoryName() + """
AS categoryName,
                       """ + InvSql.onHand("p") + """
AS onHand,
                       COALESCE(""" + InvSql.priceA("p") + """
                       , 0)
                           AS priceA,
                       p.stock_item AS stockItem,
                       p.active
                FROM parts p
                LEFT JOIN part_categories pc
                  ON pc.category_id = p.category_id
                """ + where + " " + """
                ORDER BY p.part_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPartsListWith", "rptPartsListWithOut");
    }
}
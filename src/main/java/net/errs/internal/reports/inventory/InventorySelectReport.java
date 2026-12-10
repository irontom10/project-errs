package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory Selector report: legacy rptInventorySelect
 * (frmInventorySelectorReport parameters).
 *
 * <p>Part picker feed: id, number, description, category, shop-scoped
 * derived on-hand and price-level-A retail. Filters: q (part number /
 * description search), category (name or code), stockOnly=1 (stock
 * items only).
 */
@Component
public class InventorySelectReport implements ReportFamily {

    private final ReportService reports;

    public InventorySelectReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-selector";
    }

    @Override
    public String reportName() {
        return "Inventory Selector";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.number("partId", "Part ID"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.text("categoryName", "Category"),
                ReportService.Column.number("onHand", "On Hand"),
                ReportService.Column.money("priceA", "Price A"),
                ReportService.Column.number("stockItem", "Stock Item"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order = SQL text order: onHand, priceA subqueries,
        // then WHERE predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (p.part_number LIKE ? OR p.description LIKE ?)");
            args.add(like);
            args.add(like);
        }
        String category = InvSql.str(params.filters().get("category"));
        if (category != null && !category.isBlank()) {
            where.append(" AND (pc.name = ? OR pc.category_code = ?)");
            args.add(category.trim());
            args.add(category.trim());
        }
        if (InvSql.intFilter(params.filters().get("stockOnly"), 0) == 1) {
            where.append(" AND p.stock_item = 1");
        }

        String baseQuery = """
                SELECT p.part_id AS partId,
                       p.part_number AS partNumber,
                       p.description,
                       """ + InvSql.categoryName() + """
AS categoryName,
                       """ + InvSql.onHand("p") + """
AS onHand,
                       COALESCE(""" + InvSql.priceA("p") + """
                       , 0) AS priceA,
                       p.stock_item AS stockItem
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
        return List.of("rptInventorySelect");
    }
}
package net.errs.internal.reports.inventory;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Stale Parts report: legacy rptInventoryStaleParts.
 *
 * <p>Parts with positive shop-scoped on-hand and no movement within the
 * staleness window. Filters: staleDays (window length, default 365),
 * q (part number search), category (name or code).
 */
@Component
public class InventoryStaleReport implements ReportFamily {

    private final ReportService reports;

    public InventoryStaleReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-stale";
    }

    @Override
    public String reportName() {
        return "Stale Parts";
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
                ReportService.Column.number("onHand", "On Hand"),
                ReportService.Column.date("lastMovementOn", "Last Movement"),
                ReportService.Column.number("daysStale", "Days Stale"),
                ReportService.Column.money("extValue", "Ext Value"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        int staleDays = InvSql.intFilter(
                params.filters().get("staleDays"), 365);
        LocalDate cutoff = LocalDate.now().minusDays(staleDays);

        // Parameter order = SQL text order: onHand, lastCost,
        // lastMovement subqueries inside the derived table, then the
        // outer cutoff predicate.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);
        args.add(cutoff);

        // Outer predicates run after the derived table: parameter order
        // stays onHand, lastCost, lastMovement, cutoff, q, category.
        StringBuilder where = new StringBuilder(
                " WHERE base.onHand > 0"
                + " AND (base.lastMovement IS NULL"
                + "      OR base.lastMovement < ?)");
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClause("base.partNumber", q, args));
        String category = InvSql.str(params.filters().get("category"));
        if (category != null && !category.isBlank()) {
            where.append(" AND (base.categoryName = ?"
                    + "      OR base.categoryCode = ?)");
            args.add(category.trim());
            args.add(category.trim());
        }

        String baseQuery = """
                SELECT base.partNumber, base.description, base.onHand,
                       DATE(base.lastMovement) AS lastMovementOn,
                       TIMESTAMPDIFF(DAY, DATE(base.lastMovement), CURDATE())
                           AS daysStale,
                       base.onHand * base.unitCost AS extValue
                FROM (
                    SELECT p.part_number AS partNumber, p.description,
                           COALESCE(pc.name, '') AS categoryName,
                           COALESCE(pc.category_code, '') AS categoryCode,
                           """ + InvSql.onHand("p") + """
AS onHand,
                           COALESCE(""" + InvSql.lastCost("p") + """
                           , 0)
                           AS unitCost,
                           (SELECT MAX(im2.occurred_at)
                            FROM inventory_movements im2
                            JOIN stock_locations sl2
                              ON sl2.stock_location_id = im2.stock_location_id
                            WHERE im2.part_id = p.part_id
                              AND sl2.shop_id = ?) AS lastMovement
                    FROM parts p
                    LEFT JOIN part_categories pc
                      ON pc.category_id = p.category_id
                ) base
                """ + where + " " + """
                ORDER BY daysStale DESC, base.partNumber
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryStaleParts");
    }
}
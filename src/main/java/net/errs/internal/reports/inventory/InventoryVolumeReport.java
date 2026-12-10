package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory Volume report: legacy rptInventoryHighVolume,
 * rptInventoryLowVolume and rptLLowInventoryList (legacy typo variant of
 * LowVolume, consolidated).
 *
 * <p>Usage volume per part from shop-scoped movements. Filters:
 * volumeClass=high (only parts with positive usage, most-used first) /
 * low (least-used first), from/to (movement date range; on-hand and
 * unit cost remain all-time derived values), q, category.
 */
@Component
public class InventoryVolumeReport implements ReportFamily {

    private final ReportService reports;

    public InventoryVolumeReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-volume";
    }

    @Override
    public String reportName() {
        return "Inventory Volume";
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
                ReportService.Column.number("usedQty", "Used Qty"),
                ReportService.Column.number("movementCount", "Movements"),
                ReportService.Column.money("extValue", "Ext Value"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String volumeClass = String.valueOf(
                params.filters().getOrDefault("volumeClass", ""))
                .trim().toLowerCase();

        // Parameter order = SQL text order: onHand, lastCost subqueries,
        // then shop id of the movement join, then date range.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);
        StringBuilder where = new StringBuilder(
                " WHERE sl.shop_id = ?");
        where.append(InvSql.dateClause("im.occurred_at", params.from(),
                params.to(), args));
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClauseAny(
                new String[] {"p.part_number", "p.description"}, q, args));
        String category = InvSql.str(params.filters().get("category"));
        if (category != null && !category.isBlank()) {
            where.append(" AND (pc.name = ? OR pc.category_code = ?)");
            args.add(category.trim());
            args.add(category.trim());
        }

        String having = "";
        String order = "base.usedQty DESC, base.partNumber";
        if ("high".equals(volumeClass)) {
            having = " HAVING usedQty > 0";
        } else if ("low".equals(volumeClass)) {
            order = "base.usedQty ASC, base.partNumber";
        }

        String baseQuery = """
                SELECT base.partNumber, base.description, base.onHand,
                       base.usedQty, base.movementCount,
                       base.onHand * base.unitCost AS extValue
                FROM (
                    SELECT p.part_number AS partNumber, p.description,
                           """ + InvSql.onHand("p") + """
AS onHand,
                           COALESCE(""" + InvSql.lastCost("p") + """
                           , 0)
                           AS unitCost,
                           -COALESCE(SUM(CASE WHEN im.movement_kind = 'sale'
                             THEN im.quantity_change ELSE 0 END), 0)
                             AS usedQty,
                           COUNT(im.movement_id) AS movementCount
                    FROM parts p
                    LEFT JOIN part_categories pc
                      ON pc.category_id = p.category_id
                    JOIN inventory_movements im ON im.part_id = p.part_id
                    JOIN stock_locations sl
                      ON sl.stock_location_id = im.stock_location_id
                """ + where + " " + """
                    GROUP BY p.part_id
                """ + having + " " + """
                ) base
                ORDER BY """ + " " + order + """
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryHighVolume", "rptInventoryLowVolume",
                "rptLLowInventoryList");
    }
}
package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory Worksheet report: legacy rptInventoryWorksheet.
 *
 * <p>Physical-count worksheet per stock location of the running shop:
 * expected on-hand per part/location (movement summation), latest known
 * unit cost and extended value. Filters: location (stock location code),
 * q (part number search), from/to (movement date range).
 */
@Component
public class InventoryWorksheetReport implements ReportFamily {

    private final ReportService reports;

    public InventoryWorksheetReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-worksheet";
    }

    @Override
    public String reportName() {
        return "Inventory Worksheet";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("locationCode", "Location"),
                ReportService.Column.text("partNumber", "Part #"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.text("categoryName", "Category"),
                ReportService.Column.number("onHand", "On Hand"),
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("extValue", "Ext Value"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order = SQL text order: lastCost appears twice in the
        // SELECT list, then shop id, location and q predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);

        StringBuilder where = new StringBuilder(" WHERE sl.shop_id = ?");
        String location = InvSql.str(params.filters().get("location"));
        if (location != null && !location.isBlank()) {
            where.append(" AND sl.code = ?");
            args.add(location.trim());
        }
        where.append(InvSql.dateClause("im.occurred_at", params.from(),
                params.to(), args));
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClause("p.part_number", q, args));

        String baseQuery = """
                SELECT sl.code AS locationCode,
                       p.part_number AS partNumber,
                       p.description,
                       COALESCE(pc.name, '') AS categoryName,
                       SUM(im.quantity_change) AS onHand,
                       COALESCE(""" + InvSql.lastCost("p") + """
                       , 0)
                           AS unitCost,
                       SUM(im.quantity_change) * COALESCE("""
                           + InvSql.lastCost("p") + """
                           , 0) AS extValue
                FROM inventory_movements im
                JOIN stock_locations sl
                  ON sl.stock_location_id = im.stock_location_id
                JOIN parts p ON p.part_id = im.part_id
                LEFT JOIN part_categories pc
                  ON pc.category_id = p.category_id
                """ + where + " " + """
                GROUP BY sl.stock_location_id, p.part_id
                ORDER BY sl.code, p.part_number
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryWorksheet");
    }
}
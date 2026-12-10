package net.errs.internal.reports.inventory;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory Stale Parts report: legacy rptInventoryStaleParts.
 * Parts with no recent usage (stale inventory).
 */
@Component
public class InventoryStalePartsReport implements ReportFamily {

    private final ReportService reports;

    public InventoryStalePartsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-stale";
    }

    @Override
    public String reportName() {
        return "Inventory Stale Parts";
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
                ReportService.Column.date("lastUsed", "Last Used"),
                ReportService.Column.number("onHand", "On Hand"),
                ReportService.Column.money("value", "Value")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT p.part_number AS partNumber,
                       p.description AS description,
                       MAX(w.created_at) AS lastUsed,
                       COALESCE(SUM(im.quantity_change), 0) AS onHand,
                       COALESCE(SUM(im.quantity_change), 0) * 
                           COALESCE(pp.unit_cost, 0) AS value
                FROM parts p
                LEFT JOIN work_order_parts wp ON wp.part_id = p.part_id
                LEFT JOIN work_orders w ON w.work_order_id = wp.work_order_id
                LEFT JOIN inventory_movements im ON im.part_id = p.part_id
                LEFT JOIN part_prices pp ON pp.part_id = p.part_id
                    AND pp.price_level = 'A'
                WHERE p.shop_id = ?
                GROUP BY p.part_id
                HAVING lastUsed IS NULL 
                   OR lastUsed < DATE_SUB(CURDATE(), INTERVAL 180 DAY)
                ORDER BY value DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM parts p
                WHERE p.shop_id = ?
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryStaleParts");
    }
}
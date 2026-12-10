package net.errs.internal.reports.inventory;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Inventory Low Volume report: legacy rptInventoryLowVolume + 
 * rptLLowInventoryList.
 * Parts with low usage volume.
 */
@Component
public class InventoryLowVolumeReport implements ReportFamily {

    private final ReportService reports;

    public InventoryLowVolumeReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-low-volume";
    }

    @Override
    public String reportName() {
        return "Inventory Low Volume";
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
                ReportService.Column.number("usageCount", "Usage Count"),
                ReportService.Column.money("usageTotal", "Usage Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT p.part_number AS partNumber,
                       p.description AS description,
                       COUNT(wp.work_order_part_id) AS usageCount,
                       COALESCE(SUM(wp.quantity * wp.unit_price), 0) AS usageTotal
                FROM parts p
                JOIN work_order_parts wp ON wp.part_id = p.part_id
                JOIN work_orders w ON w.work_order_id = wp.work_order_id
                WHERE w.shop_id = ?
                  AND (? IS NULL OR w.created_at >= ?)
                  AND (? IS NULL OR w.created_at <= ?)
                GROUP BY p.part_id
                HAVING usageCount <= 5
                ORDER BY usageCount ASC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM (
                    SELECT p.part_id
                    FROM parts p
                    JOIN work_order_parts wp ON wp.part_id = p.part_id
                    JOIN work_orders w ON w.work_order_id = wp.work_order_id
                    WHERE w.shop_id = ?
                      AND (? IS NULL OR w.created_at >= ?)
                      AND (? IS NULL OR w.created_at <= ?)
                    GROUP BY p.part_id
                    HAVING COUNT(wp.work_order_part_id) <= 5
                ) t
                """;
        
        List<Object> paramsList = List.of(
                reports.engines().engine().config().shopId(),
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptInventoryLowVolume", "rptLLowInventoryList");
    }
}
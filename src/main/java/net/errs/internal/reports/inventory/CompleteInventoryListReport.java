package net.errs.internal.reports.inventory;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Complete Inventory List report: legacy rptCompleteInventoryList + 
 * rptCompleteInventoryListall.
 * Lists all parts with on-hand quantities.
 */
@Component
public class CompleteInventoryListReport implements ReportFamily {

    private final ReportService reports;

    public CompleteInventoryListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "inventory-complete-list";
    }

    @Override
    public String reportName() {
        return "Complete Inventory List";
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
                ReportService.Column.money("unitCost", "Unit Cost"),
                ReportService.Column.money("totalValue", "Total Value")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT p.part_number AS partNumber,
                       p.description,
                       COALESCE(SUM(im.quantity_change), 0) AS onHand,
                       COALESCE(pp.unit_cost, 0) AS unitCost,
                       COALESCE(SUM(im.quantity_change), 0) * 
                           COALESCE(pp.unit_cost, 0) AS totalValue
                FROM parts p
                LEFT JOIN inventory_movements im ON im.part_id = p.part_id
                LEFT JOIN part_prices pp ON pp.part_id = p.part_id
                    AND pp.price_level = 'A'
                WHERE p.shop_id = ?
                GROUP BY p.part_id
                ORDER BY p.part_number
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
        return List.of("rptCompleteInventoryList", "rptCompleteInventoryListall");
    }
}
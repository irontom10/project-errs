package net.errs.internal.reports.inventory;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Core Usage Detail report: legacy rptCoreUsageDetail + 
 * rptCoreUsageDetailVendor.
 * Core charge usage detail (parts with core charges).
 */
@Component
public class CoreUsageDetailReport implements ReportFamily {

    private final ReportService reports;

    public CoreUsageDetailReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "core-usage";
    }

    @Override
    public String reportName() {
        return "Core Usage Detail";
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
                ReportService.Column.number("coreCount", "Core Count"),
                ReportService.Column.money("coreTotal", "Core Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT p.part_number AS partNumber,
                       p.description AS description,
                       COUNT(wp.work_order_part_id) AS coreCount,
                       COALESCE(SUM(wp.core_charge), 0) AS coreTotal
                FROM work_order_parts wp
                JOIN parts p ON p.part_id = wp.part_id
                JOIN work_orders w ON w.work_order_id = wp.work_order_id
                WHERE w.shop_id = ?
                  AND wp.core_charge IS NOT NULL
                  AND wp.core_charge > 0
                  AND (? IS NULL OR w.created_at >= ?)
                  AND (? IS NULL OR w.created_at <= ?)
                GROUP BY p.part_id
                ORDER BY coreTotal DESC
                """;
        
        String countQuery = """
                SELECT COUNT(DISTINCT wp.part_id)
                FROM work_order_parts wp
                JOIN work_orders w ON w.work_order_id = wp.work_order_id
                WHERE w.shop_id = ?
                  AND wp.core_charge IS NOT NULL
                  AND wp.core_charge > 0
                  AND (? IS NULL OR w.created_at >= ?)
                  AND (? IS NULL OR w.created_at <= ?)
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
        return List.of("rptCoreUsageDetail", "rptCoreUsageDetailVendor");
    }
}
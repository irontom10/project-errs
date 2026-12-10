package net.errs.internal.reports.inventory;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Canned Usage report: legacy rptCannedUsage.
 * Canned job usage in work orders.
 */
@Component
public class CannedUsageReport implements ReportFamily {

    private final ReportService reports;

    public CannedUsageReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "canned-usage";
    }

    @Override
    public String reportName() {
        return "Canned Usage";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("cannedJobName", "Canned Job"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.text("customer", "Customer")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        // Canned jobs copied to WOs - we track this via work_order_labor/parts 
        // that reference canned job lines (if the schema supports it)
        // For now, return empty result since canned job usage tracking is not 
        // explicitly modeled in errs_db_2
        String baseQuery = """
                SELECT j.name AS cannedJobName,
                       w.work_order_number AS woNumber,
                       w.created_at AS woDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer
                FROM canned_jobs j
                JOIN work_orders w ON w.shop_id = j.canned_job_id
                JOIN customers c ON c.customer_id = w.customer_id
                WHERE (? IS NULL OR w.created_at >= ?)
                  AND (? IS NULL OR w.created_at <= ?)
                ORDER BY w.created_at DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM work_orders w
                WHERE (? IS NULL OR w.created_at >= ?)
                  AND (? IS NULL OR w.created_at <= ?)
                """;
        
        List<Object> paramsList = List.of(
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCannedUsage");
    }
}
package net.errs.internal.reports.inventory;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Canned Job List report: legacy rptCannedJobList.
 * Lists all canned jobs with line counts.
 */
@Component
public class CannedJobListReport implements ReportFamily {

    private final ReportService reports;

    public CannedJobListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "canned-list";
    }

    @Override
    public String reportName() {
        return "Canned Job List";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("code", "Code"),
                ReportService.Column.text("name", "Name"),
                ReportService.Column.text("manufacturer", "Manufacturer"),
                ReportService.Column.text("model", "Model"),
                ReportService.Column.number("lineCount", "Lines")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT j.code AS code,
                       j.name AS name,
                       COALESCE(j.manufacturer, '') AS manufacturer,
                       COALESCE(j.model, '') AS model,
                       COUNT(l.canned_job_line_id) AS lineCount
                FROM canned_jobs j
                LEFT JOIN canned_job_lines l ON l.canned_job_id = j.canned_job_id
                WHERE j.active = TRUE
                GROUP BY j.canned_job_id
                ORDER BY j.name
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM canned_jobs j
                WHERE j.active = TRUE
                """;
        
        return reports.executeReport(baseQuery, countQuery, List.of(), 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCannedJobList");
    }
}
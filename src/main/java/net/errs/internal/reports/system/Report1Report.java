package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Report1 (Access leftover): legacy Report1.
 * Default Access report object (not a functional report).
 */
@Component
public class Report1Report implements ReportFamily {

    private final ReportService reports;

    public Report1Report(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "report1";
    }

    @Override
    public String reportName() {
        return "Report1 (Access Leftover)";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("info", "Info")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("info", "Report1 is a default Microsoft Access report object, not a functional Autos2000 report. No data available.");
        rows.add(row);
        
        return new ReportService.ReportResult(rows, java.util.Map.of(), 
                1, 0, 1, java.util.Map.of());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("Report1");
    }
}
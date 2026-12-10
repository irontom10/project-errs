package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Preferences report: legacy rptGLPreferences.
 * Accounting preferences and settings summary.
 */
@Component
public class GlPreferencesReport implements ReportFamily {

    private final ReportService reports;

    public GlPreferencesReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-preferences";
    }

    @Override
    public String reportName() {
        return "GL Preferences";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("setting", "Setting"),
                ReportService.Column.text("value", "Value")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        // Return shop configuration as preferences
        List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        
        java.util.Map<String, Object> row1 = new java.util.LinkedHashMap<>();
        row1.put("setting", "Shop ID");
        row1.put("value", String.valueOf(reports.engines().engine().config().shopId()));
        rows.add(row1);
        
        java.util.Map<String, Object> row2 = new java.util.LinkedHashMap<>();
        row2.put("setting", "Tax Policy");
        row2.put("value", reports.engines().engine().config().taxPolicy().name());
        rows.add(row2);
        
        java.util.Map<String, Object> row3 = new java.util.LinkedHashMap<>();
        row3.put("setting", "Negative Policy");
        row3.put("value", reports.engines().engine().config().negativePolicy().name());
        rows.add(row3);
        
        return new ReportService.ReportResult(rows, java.util.Map.of(), 
                rows.size(), 0, rows.size(), java.util.Map.of());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLPreferences");
    }
}
package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Marketing Help report: legacy rptLetterPostCardHelp.
 * Help text for marketing letter/postcard campaigns.
 */
@Component
public class MarketingHelpReport implements ReportFamily {

    private final ReportService reports;

    public MarketingHelpReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "marketing-help";
    }

    @Override
    public String reportName() {
        return "Marketing Help";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("topic", "Topic"),
                ReportService.Column.text("help", "Help Text")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        
        java.util.Map<String, Object> row1 = new java.util.LinkedHashMap<>();
        row1.put("topic", "Customer Lists");
        row1.put("help", "Use Customer List or Email Customer List reports to generate campaign recipient lists.");
        rows.add(row1);
        
        java.util.Map<String, Object> row2 = new java.util.LinkedHashMap<>();
        row2.put("topic", "Mailing Labels");
        row2.put("help", "Mailing Labels report provides address-formatted output for label printing.");
        rows.add(row2);
        
        java.util.Map<String, Object> row3 = new java.util.LinkedHashMap<>();
        row3.put("topic", "Postcards");
        row3.put("help", "Customer Postcards report formats customer data for postcard campaigns.");
        rows.add(row3);
        
        return new ReportService.ReportResult(rows, java.util.Map.of(), 
                rows.size(), 0, rows.size(), java.util.Map.of());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptLetterPostCardHelp");
    }
}
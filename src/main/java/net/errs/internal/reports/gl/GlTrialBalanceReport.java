package net.errs.internal.reports.gl;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Trial Balance report: legacy rptGLTrialBalance.
 * Shows debit/credit balances by account.
 */
@Component
public class GlTrialBalanceReport implements ReportFamily {

    private final ReportService reports;

    public GlTrialBalanceReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-trial-balance";
    }

    @Override
    public String reportName() {
        return "GL Trial Balance";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountCode", "Account Code"),
                ReportService.Column.text("accountName", "Account Name"),
                ReportService.Column.money("debit", "Debit"),
                ReportService.Column.money("credit", "Credit")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        // Use engine's trial balance computation
        var trialBalance = reports.engines().engine().closing().trialBalance(
                params.from() != null ? params.from() : java.time.LocalDate.of(1900, 1, 1),
                params.to() != null ? params.to() : java.time.LocalDate.now(),
                false);
        
        List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        for (var tot : trialBalance) {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("accountCode", tot.accountCode());
            row.put("accountName", tot.accountName());
            row.put("debit", tot.debit());
            row.put("credit", tot.credit());
            rows.add(row);
        }
        
        java.util.Map<String, Object> totals = new java.util.LinkedHashMap<>();
        totals.put("debit", java.math.BigDecimal.ZERO);
        totals.put("credit", java.math.BigDecimal.ZERO);
        
        return new ReportService.ReportResult(rows, totals, rows.size(), 
                0, rows.size(), java.util.Map.of());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLTrialBalance");
    }
}
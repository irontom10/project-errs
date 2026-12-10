package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Daily Closing report: legacy rptDailyClosing + variants (Old, Shop, ShopOld).
 * Summary of daily business activity.
 */
@Component
public class DailyClosingReport implements ReportFamily {

    private final ReportService reports;

    public DailyClosingReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "daily-closing";
    }

    @Override
    public String reportName() {
        return "Daily Closing";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("closingDate", "Date"),
                ReportService.Column.number("woCompleted", "WOs Completed"),
                ReportService.Column.money("grossTotal", "Gross Total"),
                ReportService.Column.money("taxTotal", "Tax Total"),
                ReportService.Column.number("paymentsReceived", "Payments"),
                ReportService.Column.money("paymentsTotal", "Payment Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        // Use engine's daily closing computation
        java.time.LocalDate date = params.from() != null 
                ? params.from() : java.time.LocalDate.now();
        var summary = reports.engines().engine().closing().summarize(date);
        
        List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("closingDate", summary.date().toString());
        row.put("woCompleted", summary.woCompletedCount());
        row.put("grossTotal", summary.woCompletedTotal());
        row.put("taxTotal", java.math.BigDecimal.ZERO); // not in summary
        row.put("paymentsReceived", summary.paymentsReceived());
        row.put("paymentsTotal", summary.paymentsTotal());
        rows.add(row);
        
        java.util.Map<String, Object> totals = new java.util.LinkedHashMap<>();
        totals.put("grossTotal", summary.woCompletedTotal());
        totals.put("paymentsTotal", summary.paymentsTotal());
        
        return new ReportService.ReportResult(rows, totals, 1, 0, 1, 
                java.util.Map.of());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptDailyClosing", "rptDailyClosingOld",
                "rptDailyClosingShop", "rptDailyClosingShopOld");
    }
}
package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Check Print report: legacy rptCheckPrint* variants (Bottom, Continuous, Top, Stub).
 * Check printing layout reference (check-writer module).
 */
@Component
public class CheckPrintReport implements ReportFamily {

    private final ReportService reports;

    public CheckPrintReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "check-print";
    }

    @Override
    public String reportName() {
        return "Check Print";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.money("amount", "Amount"),
                ReportService.Column.date("paidAt", "Date"),
                ReportService.Column.text("reference", "Check #")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.name AS vendorName,
                       vp.amount AS amount,
                       vp.paid_at AS paidAt,
                       COALESCE(vp.reference, '') AS reference
                FROM vendor_payments vp
                JOIN vendors v ON v.vendor_id = vp.vendor_id
                WHERE vp.shop_id = ?
                  AND (? IS NULL OR vp.paid_at >= ?)
                  AND (? IS NULL OR vp.paid_at <= ?)
                ORDER BY vp.paid_at DESC
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendor_payments vp
                WHERE vp.shop_id = ?
                  AND (? IS NULL OR vp.paid_at >= ?)
                  AND (? IS NULL OR vp.paid_at <= ?)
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
        return List.of("rptCheckPrintBottom", 
                "rptCheckPrintContinuous", "rptCheckPrintTop", 
                "rptCheckStub");
    }
}
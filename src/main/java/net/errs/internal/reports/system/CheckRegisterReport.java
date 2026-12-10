package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Check Register report: legacy rptCheckRegister.
 * Check register listing (check-writer module reference).
 */
@Component
public class CheckRegisterReport implements ReportFamily {

    private final ReportService reports;

    public CheckRegisterReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "check-register";
    }

    @Override
    public String reportName() {
        return "Check Register";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("paidAt", "Date"),
                ReportService.Column.text("checkNumber", "Check #"),
                ReportService.Column.text("vendorName", "Payee"),
                ReportService.Column.money("amount", "Amount")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT vp.paid_at AS paidAt,
                       COALESCE(vp.reference, '') AS checkNumber,
                       v.name AS vendorName,
                       vp.amount AS amount
                FROM vendor_payments vp
                JOIN vendors v ON v.vendor_id = vp.vendor_id
                WHERE vp.shop_id = ?
                  AND vp.payment_method = 'CHECK'
                  AND (? IS NULL OR vp.paid_at >= ?)
                  AND (? IS NULL OR vp.paid_at <= ?)
                ORDER BY vp.paid_at, vp.reference
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendor_payments vp
                WHERE vp.shop_id = ?
                  AND vp.payment_method = 'CHECK'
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
        return List.of("rptCheckRegister");
    }
}
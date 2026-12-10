package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Payments report: legacy rptAPPaymentSub.
 * Lists vendor payments with allocation details.
 */
@Component
public class ApPaymentsReport implements ReportFamily {

    private final ReportService reports;

    public ApPaymentsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-payments";
    }

    @Override
    public String reportName() {
        return "AP Payments";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.date("paidAt", "Paid Date"),
                ReportService.Column.money("amount", "Amount"),
                ReportService.Column.text("method", "Method"),
                ReportService.Column.text("reference", "Reference")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT v.name AS vendorName,
                       vp.paid_at AS paidAt,
                       vp.amount AS amount,
                       vp.payment_method AS method,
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
        return List.of("rptAPPaymentSub");
    }
}
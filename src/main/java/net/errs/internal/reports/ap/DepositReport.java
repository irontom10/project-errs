package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Deposit report: legacy rptDeposit + rptDepositPaySub.
 * Deposit summary for bank deposits.
 */
@Component
public class DepositReport implements ReportFamily {

    private final ReportService reports;

    public DepositReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "deposit";
    }

    @Override
    public String reportName() {
        return "Deposit";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("paidAt", "Date"),
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.money("amount", "Amount"),
                ReportService.Column.text("method", "Method")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT vp.paid_at AS paidAt,
                       v.name AS vendorName,
                       vp.amount AS amount,
                       vp.payment_method AS method
                FROM vendor_payments vp
                JOIN vendors v ON v.vendor_id = vp.vendor_id
                WHERE vp.shop_id = ?
                  AND vp.payment_method IN ('CHECK', 'CASH')
                  AND (? IS NULL OR vp.paid_at >= ?)
                  AND (? IS NULL OR vp.paid_at <= ?)
                ORDER BY vp.paid_at
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM vendor_payments vp
                WHERE vp.shop_id = ?
                  AND vp.payment_method IN ('CHECK', 'CASH')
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
        return List.of("rptDeposit", "rptDepositPaySub");
    }
}
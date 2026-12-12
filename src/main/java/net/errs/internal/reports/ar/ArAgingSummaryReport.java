package net.errs.internal.reports.ar;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Aging Summary report: legacy rptARSummaryAging.
 * Summary of AR balances by aging bucket.
 *
 * <p>Invoice-level aging of the running shop's open (issued)
 * receivables rolled up into the 0-30 / 31-60 / 61-90 / 90+ buckets —
 * the same bucket boundaries and issued_on basis as the
 * ar-aging-detail family and the engine-backed AccountingService
 * aging view. {@code from}/{@code to} narrow issued_on (inclusive
 * end day).
 *
 * <p>Fix notes (live audit): the previous SQL passed a bare
 * subquery to SUM ({@code SUM(SELECT SUM(amount) ...)}) which
 * MariaDB rejects with a syntax error (ERROR 1064) — aggregates take
 * scalar expressions, not bare subqueries. Allocated payments are
 * now a per-invoice scalar subquery inside a derived table, then
 * summed per bucket (no invoice x payment fan-out; see
 * ArCustomerListReport for the canonical pattern).
 *
 * <p>Isolation: invoices.shop_id scopes the rows (customers is a
 * global table, not needed here). Base and count queries share one
 * parameter list via the count-of-derived-table convention.
 */
@Component
public class ArAgingSummaryReport implements ReportFamily {

    private final ReportService reports;

    public ArAgingSummaryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-aging-summary";
    }

    @Override
    public String reportName() {
        return "AR Aging Summary";
    }

    @Override
    public String category() {
        return "AR";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("agingBucket", "Aging Bucket"),
                ReportService.Column.number("invoiceCount", "Invoice Count"),
                ReportService.Column.money("totalAmount", "Total Amount"),
                ReportService.Column.money("totalPaid", "Total Paid"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        StringBuilder where = new StringBuilder(
                " WHERE i.shop_id = ? AND i.status = 'issued'");
        if (params.from() != null) {
            where.append(" AND i.issued_on >= ?");
            args.add(params.from());
        }
        if (params.to() != null) {
            where.append(" AND i.issued_on <= ?");
            args.add(params.to());
        }

        String baseQuery = """
                SELECT t.agingBucket,
                       COUNT(*) AS invoiceCount,
                       COALESCE(SUM(t.totalAmount), 0) AS totalAmount,
                       COALESCE(SUM(t.paidAmount), 0) AS totalPaid,
                       COALESCE(SUM(t.totalAmount), 0)
                           - COALESCE(SUM(t.paidAmount), 0) AS balance
                FROM (
                    SELECT CASE
                               WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE())
                                    <= 30 THEN '0-30'
                               WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE())
                                    <= 60 THEN '31-60'
                               WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE())
                                    <= 90 THEN '61-90'
                               ELSE '90+'
                           END AS agingBucket,
                           i.total_amount AS totalAmount,
                           COALESCE((SELECT SUM(a.amount)
                               FROM customer_payment_allocations a
                               WHERE a.invoice_id = i.invoice_id), 0)
                               AS paidAmount
                    FROM invoices i""" + where + """
                ) t
                GROUP BY t.agingBucket
                ORDER BY t.agingBucket
                """;

        return reports.executeReport(baseQuery,
                "SELECT COUNT(*) FROM (" + baseQuery + ") report_count",
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptARSummaryAging");
    }
}
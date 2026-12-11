package net.errs.internal.reports.system;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Sales Totals report: legacy rptMTDSalesTotals, rptQTDSalesTotals and
 * rptYTDSalesTotals (report matrix route summary: sales-totals
 * consolidates the three period variants, System category).
 *
 * <p>Per-day sales totals for a period-to-date window: invoices issued
 * (count, distinct work orders invoiced, subtotal, tax, total — matrix
 * tables work_orders/invoices) with same-day customer payments received
 * (count, total). period filter: {@code mtd} (default), {@code qtd},
 * {@code ytd}; invalid values raise Validation (400). Explicit
 * from/to parameters override the period window. Shop isolation via
 * invoices.shop_id / customer_payments.shop_id.
 */
@Component
public class SalesTotalsReport implements ReportFamily {

    private final ReportService reports;

    public SalesTotalsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "sales-totals";
    }

    @Override
    public String reportName() {
        return "Sales Totals";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("salesDate", "Date"),
                ReportService.Column.number("invoiceCount", "Invoices"),
                ReportService.Column.number("woCount", "Work Orders"),
                ReportService.Column.money("subtotal", "Subtotal"),
                ReportService.Column.money("taxAmount", "Tax"),
                ReportService.Column.money("totalAmount", "Total"),
                ReportService.Column.number("paymentCount", "Payments"),
                ReportService.Column.money("paymentsTotal", "Payments Total"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String period = SysSql.enumFilter(params.filters().get("period"),
                "mtd", "mtd", "qtd", "ytd");
        LocalDate today = LocalDate.now();
        LocalDate end = params.to() != null ? params.to() : today;
        LocalDate start = params.from() != null ? params.from()
                : switch (period) {
                    case "qtd" -> LocalDate.of(today.getYear(),
                            ((today.getMonthValue() - 1) / 3) * 3 + 1, 1);
                    case "ytd" -> LocalDate.of(today.getYear(), 1, 1);
                    default -> today.withDayOfMonth(1);
                };

        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(start);
        args.add(end);
        args.add(shopId);
        args.add(start);
        args.add(end.plusDays(1));

        String baseQuery = """
                SELECT d.salesDate AS salesDate,
                       d.invoiceCount AS invoiceCount,
                       d.woCount AS woCount,
                       d.subtotal AS subtotal,
                       d.taxAmount AS taxAmount,
                       d.totalAmount AS totalAmount,
                       COALESCE(p.paymentCount, 0) AS paymentCount,
                       COALESCE(p.paymentsTotal, 0) AS paymentsTotal
                FROM (SELECT DATE(i.issued_on) AS salesDate,
                             COUNT(*) AS invoiceCount,
                             COUNT(DISTINCT i.work_order_id) AS woCount,
                             COALESCE(SUM(i.subtotal), 0) AS subtotal,
                             COALESCE(SUM(i.tax_amount), 0) AS taxAmount,
                             COALESCE(SUM(i.total_amount), 0)
                                 AS totalAmount
                      FROM invoices i
                      WHERE i.shop_id = ?
                        AND i.status <> 'void'
                        AND i.issued_on IS NOT NULL
                        AND i.issued_on >= ?
                        AND i.issued_on <= ?
                      GROUP BY DATE(i.issued_on)) d
                LEFT JOIN (SELECT DATE(cp.received_at) AS payDate,
                                  COUNT(*) AS paymentCount,
                                  COALESCE(SUM(cp.amount), 0)
                                      AS paymentsTotal
                           FROM customer_payments cp
                           WHERE cp.shop_id = ?
                             AND cp.received_at >= ?
                             AND cp.received_at < ?
                           GROUP BY DATE(cp.received_at)) p
                  ON p.payDate = d.salesDate
                ORDER BY d.salesDate
                """;

        return reports.executeReport(baseQuery, SysSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptMTDSalesTotals", "rptQTDSalesTotals",
                "rptYTDSalesTotals");
    }
}
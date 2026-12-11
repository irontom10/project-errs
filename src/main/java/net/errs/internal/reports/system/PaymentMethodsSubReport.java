package net.errs.internal.reports.system;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Payment Methods Subreport: legacy rptPaymentMethodsSub (report matrix
 * row, System category; matrix tables customer_payments +
 * vendor_payments).
 *
 * <p>Summary of payment activity by payment method, split by direction:
 * RECEIPT rows aggregate {@code customer_payments} (received_at),
 * PAYMENT rows aggregate {@code vendor_payments} (paid_at). Optional
 * {@code method} filter (exact, applied to both directions); date
 * range applies to received_at/paid_at. Shop isolation via
 * shop_id on both payment tables.
 */
@Component
public class PaymentMethodsSubReport implements ReportFamily {

    private final ReportService reports;

    public PaymentMethodsSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "payment-methods-sub";
    }

    @Override
    public String reportName() {
        return "Payment Methods Sub";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("direction", "Direction"),
                ReportService.Column.text("paymentMethod", "Payment Method"),
                ReportService.Column.number("paymentCount", "Payments"),
                ReportService.Column.money("totalAmount", "Total Amount"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String method = SysSql.str(params.filters().get("method"));
        boolean hasMethod = method != null && !method.isEmpty();

        // Each branch consumes: shop id, optional method, date params —
        // in that textual order.
        List<Object> args = new ArrayList<>();
        String receiptWhere = branchWhere(shopId, params, args,
                "cp.shop_id", "cp.payment_method", hasMethod, method,
                "cp.received_at");
        String paymentWhere = branchWhere(shopId, params, args,
                "vp.shop_id", "vp.payment_method", hasMethod, method,
                "vp.paid_at");

        // Explicit "\n" separators at every concat point: a text block
        // opening delimiter's line terminator is NOT part of its
        // content, so a variable between two blocks can otherwise glue
        // its trailing "?" onto the next block's first keyword.
        String baseQuery = """
                SELECT 'RECEIPT' AS direction,
                       cp.payment_method AS paymentMethod,
                       COUNT(*) AS paymentCount,
                       COALESCE(SUM(cp.amount), 0) AS totalAmount
                FROM customer_payments cp""" + receiptWhere
                + "\nGROUP BY cp.payment_method\n"
                + """
                UNION ALL
                SELECT 'PAYMENT' AS direction,
                       vp.payment_method AS paymentMethod,
                       COUNT(*) AS paymentCount,
                       COALESCE(SUM(vp.amount), 0) AS totalAmount
                FROM vendor_payments vp""" + paymentWhere
                + "\nGROUP BY vp.payment_method\n"
                + """
                ORDER BY direction, paymentMethod
                """;

        return reports.executeReport(baseQuery, SysSql.countOf(baseQuery),
                args, params, columns());
    }

    private String branchWhere(long shopId,
            ReportService.ReportParams params, List<Object> args,
            String shopCol, String methodCol, boolean hasMethod,
            String method, String dateCol) {
        args.add(shopId);
        StringBuilder where = new StringBuilder(" WHERE ")
                .append(shopCol).append(" = ?");
        if (hasMethod) {
            where.append(" AND ").append(methodCol).append(" = ?");
            args.add(method);
        }
        where.append(SysSql.dateClause(dateCol, params.from(),
                params.to(), args));
        return " " + where;
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptPaymentMethodsSub");
    }
}
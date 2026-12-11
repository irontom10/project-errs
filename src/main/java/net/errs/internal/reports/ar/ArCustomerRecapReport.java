package net.errs.internal.reports.ar;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Customer Recap report: legacy rptARCustRecap.
 * Customer AR recap with balance summary.
 */
@Component
public class ArCustomerRecapReport implements ReportFamily {

    private final ReportService reports;

    public ArCustomerRecapReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-cust-recap";
    }

    @Override
    public String reportName() {
        return "AR Customer Recap";
    }

    @Override
    public String category() {
        return "AR";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.money("totalCharges", "Charges"),
                ReportService.Column.money("totalPayments", "Payments"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Scalar subqueries (no invoice x payment fan-out); shop isolation
        // via invoices/customer_payments shop_id (customers is global).
        String baseQuery = """
                SELECT t.customerId, t.customerName,
                       t.totalCharges, t.totalPayments,
                       t.totalCharges - t.totalPayments AS balance
                FROM (
                    SELECT c.customer_id AS customerId,
                           TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                               COALESCE(c.first_name, ''), ' ',
                               COALESCE(c.last_name, ''))) AS customerName,
                           (SELECT COALESCE(SUM(i.total_amount), 0)
                              FROM invoices i
                             WHERE i.customer_id = c.customer_id
                               AND i.shop_id = ?
                               AND i.status IN ('issued', 'paid'))
                               AS totalCharges,
                           (SELECT COALESCE(SUM(cp.amount), 0)
                              FROM customer_payments cp
                             WHERE cp.customer_id = c.customer_id
                               AND cp.shop_id = ?) AS totalPayments
                    FROM customers c
                    WHERE c.deleted_at IS NULL
                ) t
                WHERE t.totalCharges - t.totalPayments != 0
                ORDER BY balance DESC
                """;

        String countQuery = """
                SELECT COUNT(*)
                FROM (
                    SELECT c.customer_id AS customerId,
                           (SELECT COALESCE(SUM(i.total_amount), 0)
                              FROM invoices i
                             WHERE i.customer_id = c.customer_id
                               AND i.shop_id = ?
                               AND i.status IN ('issued', 'paid'))
                               AS totalCharges,
                           (SELECT COALESCE(SUM(cp.amount), 0)
                              FROM customer_payments cp
                             WHERE cp.customer_id = c.customer_id
                               AND cp.shop_id = ?) AS totalPayments
                    FROM customers c
                    WHERE c.deleted_at IS NULL
                ) t
                WHERE t.totalCharges - t.totalPayments != 0
                """;

        List<Object> args = List.of(shopId, shopId);

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptARCustRecap");
    }
}
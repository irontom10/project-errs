package net.errs.internal.reports.marketing;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Customer Sub report: legacy rptCustomersSub.
 * Customer list subreport variant.
 */
@Component
public class CustomerSubReport implements ReportFamily {

    private final ReportService reports;

    public CustomerSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "customer-sub";
    }

    @Override
    public String reportName() {
        return "Customer Sub";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "ID"),
                ReportService.Column.text("companyName", "Company"),
                ReportService.Column.text("contactName", "Contact"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.text("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Scalar subqueries everywhere (no contacts x invoices x payments
        // fan-out); shop isolation via invoices/customer_payments shop_id.
        // Lists all customers (marketing list — no balance filter).
        String inner = """
                SELECT c.customer_id AS customerId,
                       COALESCE(c.company_name, '') AS companyName,
                       (SELECT TRIM(CONCAT(COALESCE(cc.first_name, ''), ' ',
                               COALESCE(cc.last_name, '')))
                          FROM customer_contacts cc
                         WHERE cc.customer_id = c.customer_id
                         LIMIT 1) AS contactName,
                       (SELECT COALESCE(cc.phone, '')
                          FROM customer_contacts cc
                         WHERE cc.customer_id = c.customer_id
                         LIMIT 1) AS phone,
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
                """;

        String baseQuery = "SELECT t.customerId, t.companyName,"
                + " t.contactName, t.phone,"
                + " t.totalCharges - t.totalPayments AS balance"
                + " FROM (" + inner + ") t ORDER BY t.companyName";
        String countQuery = "SELECT COUNT(*) FROM (" + inner + ") t";

        List<Object> args = List.of(shopId, shopId);

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCustomersSub");
    }
}
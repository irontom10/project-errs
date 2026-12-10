package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Closed WO Balance (wo-closed-balance): legacy rptWOClosedBalance.
 * Closed work orders with their invoice balance: invoice total minus
 * customer payment allocations. Filter "balanceOnly=true" restricts to
 * rows with a non-zero balance. Date range applies to issued_on.
 */
@Component
public class WoClosedBalanceReport extends WoReportSupport
        implements ReportFamily {

    public WoClosedBalanceReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-closed-balance";
    }

    @Override
    public String reportName() {
        return "Closed WO Balance";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("invoiceNumber", "Invoice #"),
                ReportService.Column.date("invoiceDate", "Invoice Date"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.money("invoiceTotal", "Invoice Total"),
                ReportService.Column.money("paidAmount", "Paid"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM work_orders w
                JOIN invoices i ON i.work_order_id = w.work_order_id
                JOIN customers c ON c.customer_id = i.customer_id
                WHERE w.shop_id = ?
                  AND w.deleted_at IS NULL
                  AND w.status = 'closed'
                  AND i.status <> 'void'
                """;
        fromWhere += dateRange("i.issued_on", params, args);
        fromWhere += filterEqId("customerId", "i.customer_id", params, args);

        String selectRow = """
                SELECT w.work_order_number AS woNumber,
                       i.invoice_number AS invoiceNumber,
                       i.issued_on AS invoiceDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       i.total_amount AS invoiceTotal,
                       (SELECT COALESCE(SUM(cpalloc.amount), 0)
                          FROM customer_payment_allocations cpalloc
                         WHERE cpalloc.invoice_id = i.invoice_id)
                           AS paidAmount,
                       i.total_amount
                         - (SELECT COALESCE(SUM(cpalloc.amount), 0)
                              FROM customer_payment_allocations cpalloc
                             WHERE cpalloc.invoice_id = i.invoice_id)
                           AS balance
                """.stripTrailing() + "\n" + fromWhere;

        String balanceOnly = "true".equalsIgnoreCase(
                filterVal(params, "balanceOnly")) ? " WHERE t.balance <> 0"
                : "";

        String baseQuery = "SELECT t.* FROM (" + selectRow + ") t"
                + balanceOnly + " ORDER BY t.invoiceDate DESC,"
                + " t.invoiceNumber";
        String countQuery = "SELECT COUNT(*) FROM (" + selectRow + ") t"
                + balanceOnly;
        String totalsQuery = "SELECT COALESCE(SUM(t.invoiceTotal), 0)"
                + " AS invoiceTotal,"
                + " COALESCE(SUM(t.paidAmount), 0) AS paidAmount,"
                + " COALESCE(SUM(t.balance), 0) AS balance"
                + " FROM (" + selectRow + ") t" + balanceOnly;

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptWOClosedBalance");
    }
}

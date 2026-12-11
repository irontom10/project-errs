package net.errs.internal.reports.ar;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Customer Statements report: legacy rptARCustomerStatements +
 * rptARCustStateSingle variant.
 * Customer statement with invoices and payments.
 *
 * <p>One row per issued/paid invoice of the running shop with
 * allocated payments (customer_payment_allocations) and balance due.
 * {@code from}/{@code to} narrow issued_on (inclusive end day);
 * {@code customer} filter (rptARCustStateSingle single-customer
 * variant) is a numeric id or a company/first/last name search.
 *
 * <p>Fix notes (live audit): the previous SQL passed a bare subquery
 * to SUM ({@code SUM(SELECT SUM(amount) ...)}) which MariaDB rejects
 * with a syntax error (ERROR 1064). Paid amounts are now a per-invoice
 * scalar subquery (no invoice x payment fan-out; see
 * ArCustomerListReport for the canonical pattern).
 *
 * <p>Isolation: invoices.shop_id scopes the rows; customers is a
 * global table (no shop_id — verified against errs_db_2) joined for
 * the display name only. Base and count queries share one parameter
 * list via the count-of-derived-table convention.
 */
@Component
public class ArCustomerStatementsReport implements ReportFamily {

    private final ReportService reports;

    public ArCustomerStatementsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-statements";
    }

    @Override
    public String reportName() {
        return "AR Customer Statements";
    }

    @Override
    public String category() {
        return "AR";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerId", "Customer ID"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.text("invoiceNumber", "Invoice #"),
                ReportService.Column.date("issuedOn", "Issued"),
                ReportService.Column.money("totalAmount", "Total"),
                ReportService.Column.money("paidAmount", "Paid"),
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
                " WHERE i.shop_id = ? AND i.status IN ('issued', 'paid')");
        if (params.from() != null) {
            where.append(" AND i.issued_on >= ?");
            args.add(params.from());
        }
        if (params.to() != null) {
            where.append(" AND i.issued_on <= ?");
            args.add(params.to());
        }
        Object customer = params.filters().get("customer");
        String cs = customer == null ? null : customer.toString().trim();
        if (cs != null && !cs.isEmpty()) {
            Long customerId = tryLong(cs);
            if (customerId != null) {
                args.add(customerId);
                where.append(" AND i.customer_id = ?");
            } else {
                String like = "%" + cs + "%";
                args.add(like);
                args.add(like);
                args.add(like);
                where.append(" AND (COALESCE(c.company_name, '') LIKE ?"
                        + " OR COALESCE(c.first_name, '') LIKE ?"
                        + " OR COALESCE(c.last_name, '') LIKE ?)");
            }
        }

        String baseQuery = """
                SELECT i.customer_id AS customerId,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                       COALESCE(c.first_name, ''), ' ',
                       COALESCE(c.last_name, ''))) AS customerName,
                       i.invoice_number AS invoiceNumber,
                       i.issued_on AS issuedOn,
                       i.total_amount AS totalAmount,
                       COALESCE((SELECT SUM(a.amount)
                           FROM customer_payment_allocations a
                           WHERE a.invoice_id = i.invoice_id), 0)
                           AS paidAmount,
                       i.total_amount - COALESCE((SELECT SUM(a.amount)
                           FROM customer_payment_allocations a
                           WHERE a.invoice_id = i.invoice_id), 0)
                           AS balance
                FROM invoices i
                JOIN customers c ON c.customer_id = i.customer_id"""
                + where + """

                ORDER BY c.customer_id, i.issued_on
                """;

        return reports.executeReport(baseQuery,
                "SELECT COUNT(*) FROM (" + baseQuery + ") report_count",
                args, params, columns());
    }

    private static Long tryLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptARCustomerStatements", "rptARCustStateSingle");
    }
}
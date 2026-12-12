package net.errs.internal.reports.ar;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AR Detail Aging report: legacy rptARDetailAging (report matrix row,
 * AR category; matrix tables customers, invoices,
 * customer_payment_allocations, customer_payments; filter "aging
 * buckets").
 *
 * <p>Invoice-level aging of the running shop's open receivables: one
 * row per issued (unposted-closed) invoice with days outstanding,
 * allocated payments (customer_payment_allocations), balance due and
 * the aging bucket (0-30 / 31-60 / 61-90 / 90+, the same bucket
 * boundaries as the engine-backed AccountingService aging view).
 * {@code bucket} filter narrows to one bucket (invalid values raise
 * Validation, 400); {@code customer} filter is a numeric id or a
 * name search; from/to narrow issued_on. Summary aging per customer
 * is the separate ar-aging-summary family; invoice_lines is not
 * needed for invoice-level detail (documented consolidation).
 *
 * <p>Isolation: invoices.shop_id scopes the rows; customers is a
 * global table (no shop_id — verified against errs_db_2) joined for
 * the display name only.
 */
@Component
public class ArDetailAgingReport implements ReportFamily {

    private static final String[] BUCKETS =
            {"0-30", "31-60", "61-90", "90+"};

    private final ReportService reports;

    public ArDetailAgingReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ar-aging-detail";
    }

    @Override
    public String reportName() {
        return "AR Detail Aging";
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
                ReportService.Column.text("invoiceNumber", "Invoice"),
                ReportService.Column.date("issuedOn", "Issued"),
                ReportService.Column.number("daysOutstanding", "Days"),
                ReportService.Column.money("totalAmount", "Total"),
                ReportService.Column.money("allocated", "Allocated"),
                ReportService.Column.money("balanceDue", "Balance Due"),
                ReportService.Column.text("bucket", "Bucket"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        String bucket = null;
        Object bucketFilter = params.filters().get("bucket");
        if (bucketFilter != null && !bucketFilter.toString().isBlank()) {
            String b = bucketFilter.toString().trim();
            bucket = null;
            for (String allowed : BUCKETS) {
                if (allowed.equals(b)) bucket = allowed;
            }
            if (bucket == null) {
                throw new ErrsException.Validation(
                        "invalid filter value: " + bucketFilter);
            }
        }

        Object customer = params.filters().get("customer");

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

        String having = bucket == null ? "" : " HAVING bucket = ?";
        if (bucket != null) {
            args.add(bucket);
        }

        String baseQuery = """
                SELECT i.customer_id AS customerId,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                       COALESCE(c.first_name, ''), ' ',
                       COALESCE(c.last_name, ''))) AS customerName,
                       i.invoice_number AS invoiceNumber,
                       i.issued_on AS issuedOn,
                       TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE())
                           AS daysOutstanding,
                       i.total_amount AS totalAmount,
                       COALESCE((SELECT SUM(a.amount)
                           FROM customer_payment_allocations a
                           WHERE a.invoice_id = i.invoice_id), 0)
                           AS allocated,
                       i.total_amount - COALESCE((SELECT SUM(a.amount)
                           FROM customer_payment_allocations a
                           WHERE a.invoice_id = i.invoice_id), 0)
                           AS balanceDue,
                       CASE
                           WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE()) <= 30
                               THEN '0-30'
                           WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE()) <= 60
                               THEN '31-60'
                           WHEN TIMESTAMPDIFF(DAY, DATE(i.issued_on), CURDATE()) <= 90
                               THEN '61-90'
                           ELSE '90+'
                       END AS bucket
                FROM invoices i
                JOIN customers c ON c.customer_id = i.customer_id"""
                + where + having + """
                
                ORDER BY daysOutstanding DESC, customerName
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
        return List.of("rptARDetailAging");
    }
}
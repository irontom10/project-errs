package net.errs.internal.reports.ap;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * AP Purchases DR report: legacy rptAPPurchasesDR.
 * Purchase detail by date range (DR = detail report).
 *
 * <p>Fix notes: the previous build passed {@code params.from()}/
 * {@code params.to()} through {@link List#of}, which throws NPE on the
 * default (no-date) request — HTTP 500 with empty body. The date range
 * is now a dynamic clause shared verbatim by page and count queries
 * (placeholder counts always match). {@code vendor_bills.bill_date} is
 * a DATE column: inclusive {@code [from, to]} range. Shop isolation via
 * {@code vendor_bills.shop_id}; optional {@code vendor} filter (400 on
 * malformed input).
 */
@Component
public class ApPurchasesDrReport implements ReportFamily {

    private final ReportService reports;

    public ApPurchasesDrReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "ap-purchases";
    }

    @Override
    public String reportName() {
        return "AP Purchases";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.date("billDate", "Bill Date"),
                ReportService.Column.text("billNumber", "Bill #"),
                ReportService.Column.money("subtotal", "Subtotal"),
                ReportService.Column.money("taxAmount", "Tax"),
                ReportService.Column.money("totalAmount", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        StringBuilder where = new StringBuilder(" WHERE vb.shop_id = ?");
        where.append(idFilter(params, "vendor", "vb.vendor_id", args));
        dateRange(where, args, "vb.bill_date", params.from(), params.to());

        String fromWhere = """
                 FROM vendor_bills vb
                 JOIN vendors v ON v.vendor_id = vb.vendor_id
                """ + where;

        String baseQuery = """
                SELECT v.name AS vendorName,
                       vb.bill_date AS billDate,
                       vb.vendor_invoice_number AS billNumber,
                       vb.subtotal AS subtotal,
                       vb.tax_amount AS taxAmount,
                       vb.total_amount AS totalAmount
                """ + fromWhere + """

                 ORDER BY vb.bill_date DESC
                """;

        String countQuery = "SELECT COUNT(*) " + fromWhere;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    /** Whitelisted numeric id filter; 400 on malformed input. */
    private static String idFilter(ReportService.ReportParams rp,
            String name, String sqlCol, List<Object> args) {
        Object v = rp.filters().get(name);
        if (v == null || v.toString().isBlank()) return "";
        long id;
        try {
            id = Long.parseLong(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "filter " + name + " must be numeric: " + v);
        }
        args.add(id);
        return " AND " + sqlCol + " = ?";
    }

    /** Inclusive range for DATE columns. */
    private static void dateRange(StringBuilder where, List<Object> args,
            String col, java.time.LocalDate from, java.time.LocalDate to) {
        if (from != null) {
            where.append(" AND ").append(col).append(" >= ?");
            args.add(from);
        }
        if (to != null) {
            where.append(" AND ").append(col).append(" <= ?");
            args.add(to);
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptAPPurchasesDR");
    }
}
package net.errs.internal.reports.system;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Check Register report: legacy rptCheckRegister.
 * Check register listing (check-writer module reference).
 *
 * <p>Fix notes: the previous build passed {@code params.from()}/
 * {@code params.to()} through {@link List#of}, which throws NPE on the
 * default (no-date) request — HTTP 500 with empty body. The date range
 * is now a dynamic clause shared verbatim by page and count queries
 * (placeholder counts always match). {@code vendor_payments.paid_at} is
 * a DATETIME: whole-day inclusive range ({@code < to + 1 day}); display
 * date via {@code DATE()}. Shop isolation via
 * {@code vendor_payments.shop_id}; optional {@code vendor} filter (400
 * on malformed input).
 */
@Component
public class CheckRegisterReport implements ReportFamily {

    private final ReportService reports;

    public CheckRegisterReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "check-register";
    }

    @Override
    public String reportName() {
        return "Check Register";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("paidAt", "Date"),
                ReportService.Column.text("checkNumber", "Check #"),
                ReportService.Column.text("vendorName", "Payee"),
                ReportService.Column.money("amount", "Amount")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        StringBuilder where = new StringBuilder(
                " WHERE vp.shop_id = ? AND vp.payment_method = 'CHECK'");
        where.append(idFilter(params, "vendor", "vp.vendor_id", args));
        dateTimeRange(where, args, "vp.paid_at", params.from(), params.to());

        String fromWhere = """
                 FROM vendor_payments vp
                 JOIN vendors v ON v.vendor_id = vp.vendor_id
                """ + where;

        String baseQuery = """
                SELECT DATE(vp.paid_at) AS paidAt,
                       COALESCE(vp.reference, '') AS checkNumber,
                       v.name AS vendorName,
                       vp.amount AS amount
                """ + fromWhere + """

                 ORDER BY vp.paid_at, vp.reference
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

    /** Whole-day inclusive range for DATETIME columns. */
    private static void dateTimeRange(StringBuilder where,
            List<Object> args, String col, LocalDate from, LocalDate to) {
        if (from != null) {
            where.append(" AND ").append(col).append(" >= ?");
            args.add(from);
        }
        if (to != null) {
            where.append(" AND ").append(col).append(" < ?");
            args.add(to.plusDays(1));
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCheckRegister");
    }
}
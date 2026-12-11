package net.errs.internal.reports.system;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Check Print report: legacy rptCheckPrint* variants (Bottom,
 * Continuous, Top, Stub). Check printing layout reference
 * (check-writer module).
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
public class CheckPrintReport implements ReportFamily {

    private final ReportService reports;

    public CheckPrintReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "check-print";
    }

    @Override
    public String reportName() {
        return "Check Print";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("vendorName", "Vendor"),
                ReportService.Column.money("amount", "Amount"),
                ReportService.Column.date("paidAt", "Date"),
                ReportService.Column.text("reference", "Check #")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        StringBuilder where = new StringBuilder(" WHERE vp.shop_id = ?");
        where.append(idFilter(params, "vendor", "vp.vendor_id", args));
        dateTimeRange(where, args, "vp.paid_at", params.from(), params.to());

        String fromWhere = """
                 FROM vendor_payments vp
                 JOIN vendors v ON v.vendor_id = vp.vendor_id
                """ + where;

        String baseQuery = """
                SELECT v.name AS vendorName,
                       vp.amount AS amount,
                       DATE(vp.paid_at) AS paidAt,
                       COALESCE(vp.reference, '') AS reference
                """ + fromWhere + """

                 ORDER BY vp.paid_at DESC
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
        return List.of("rptCheckPrintBottom",
                "rptCheckPrintContinuous", "rptCheckPrintTop",
                "rptCheckStub");
    }
}
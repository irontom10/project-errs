package net.errs.internal.reports.gl;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Transaction Details report: legacy rptGLTransactionDetails*
 * variants. Detailed transaction listing by account/date.
 *
 * <p>Fix notes: the previous build passed {@code params.from()}/
 * {@code params.to()} through {@link List#of}, which throws NPE on the
 * default (no-date) request — HTTP 500 with empty body. The date range
 * is now a dynamic clause shared verbatim by page and count queries
 * (placeholder counts always match). {@code journal_entries.entry_date}
 * is a DATE column: inclusive {@code [from, to]} range. Shop isolation
 * via {@code ledger_accounts.shop_id}; optional {@code account} filter
 * (numeric ledger_account_id, 400 on malformed input).
 */
@Component
public class GlTransactionDetailsReport implements ReportFamily {

    private final ReportService reports;

    public GlTransactionDetailsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-txn-details";
    }

    @Override
    public String reportName() {
        return "GL Transaction Details";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("entryNumber", "Entry #"),
                ReportService.Column.date("entryDate", "Date"),
                ReportService.Column.text("accountCode", "Account"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.money("debit", "Debit"),
                ReportService.Column.money("credit", "Credit")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(reports.engines().engine().config().shopId());

        StringBuilder where = new StringBuilder(
                " WHERE a.shop_id = ? AND j.status = 'posted'");
        where.append(idFilter(params, "account", "a.ledger_account_id",
                args));
        dateRange(where, args, "j.entry_date", params.from(), params.to());

        String fromWhere = """
                 FROM journal_lines l
                 JOIN journal_entries j
                       ON j.journal_entry_id = l.journal_entry_id
                 JOIN ledger_accounts a
                       ON a.ledger_account_id = l.ledger_account_id
                """ + where;

        String baseQuery = """
                SELECT j.entry_number AS entryNumber,
                       j.entry_date AS entryDate,
                       a.account_code AS accountCode,
                       COALESCE(l.description, '') AS description,
                       l.debit AS debit,
                       l.credit AS credit
                """ + fromWhere + """

                 ORDER BY j.entry_date, j.entry_number, l.line_number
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
        return List.of("rptGLTransactionDetailsByAccount/Subaccount",
                "rptGLTransactionDetailsbyDate/Account",
                "rptGLTransactionDetailsbyDate/GL ID");
    }
}
package net.errs.internal.reports.gl;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL General Journal report: legacy rptGLGeneralJournal + variants.
 * Lists all journal entries in a date range.
 *
 * <p>Fix notes: the previous build passed {@code params.from()}/
 * {@code params.to()} through {@link List#of}, which throws NPE on the
 * default (no-date) request — HTTP 500 with empty body. The date range
 * is now a dynamic clause shared verbatim by page and count queries
 * (placeholder counts always match). {@code journal_entries.entry_date}
 * is a DATE column: inclusive {@code [from, to]} range. Debit/credit
 * per row are the entry's line sums (GROUP BY entry, no fan-out). Shop
 * isolation via {@code journal_entries.shop_id}; optional {@code
 * account} filter (numeric ledger_account_id — entries touching that
 * account, 400 on malformed input).
 */
@Component
public class GlGeneralJournalReport implements ReportFamily {

    private final ReportService reports;

    public GlGeneralJournalReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-general-journal";
    }

    @Override
    public String reportName() {
        return "GL General Journal";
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
                ReportService.Column.text("description", "Description"),
                ReportService.Column.text("sourceKind", "Source"),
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
                " WHERE j.shop_id = ? AND j.status = 'posted'");
        dateRange(where, args, "j.entry_date", params.from(), params.to());
        String account = filterVal(params, "account");
        if (account != null) {
            long accountId;
            try {
                accountId = Long.parseLong(account.trim());
            } catch (NumberFormatException e) {
                throw new ErrsException.Validation(
                        "filter account must be numeric: " + account);
            }
            where.append("""
                     AND EXISTS (SELECT 1 FROM journal_lines fl
                                 WHERE fl.journal_entry_id
                                       = j.journal_entry_id
                                   AND fl.ledger_account_id = ?)""");
            args.add(accountId);
        }

        String baseQuery = """
                SELECT j.entry_number AS entryNumber,
                       j.entry_date AS entryDate,
                       COALESCE(j.description, '') AS description,
                       COALESCE(j.source_kind, '') AS sourceKind,
                       COALESCE(SUM(l.debit), 0) AS debit,
                       COALESCE(SUM(l.credit), 0) AS credit
                FROM journal_entries j
                LEFT JOIN journal_lines l
                       ON l.journal_entry_id = j.journal_entry_id
                """ + where + """

                 GROUP BY j.journal_entry_id
                 ORDER BY j.entry_date, j.entry_number
                """;

        String countQuery = """
                SELECT COUNT(*)
                FROM journal_entries j
                """ + where;

        return reports.executeReport(baseQuery, countQuery, args,
                params, columns());
    }

    /** Filter value or null when absent/blank. */
    private static String filterVal(ReportService.ReportParams rp,
            String name) {
        Object v = rp.filters().get(name);
        return v == null || v.toString().isBlank() ? null : v.toString();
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
        return List.of("rptGLGeneralJournal",
                "rptGLGeneralJournalAllEntries",
                "rptGLGeneralJournalReport");
    }
}
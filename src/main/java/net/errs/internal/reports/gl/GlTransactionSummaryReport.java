package net.errs.internal.reports.gl;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Transaction Summary report: legacy rptGLTransactionSummary*
 * variants. Summary by account or date.
 *
 * <p>Fix notes: two defects. (1) The previous build passed
 * {@code params.from()}/{@code params.to()} through {@link List#of}
 * (NPE — HTTP 500 empty body — on the default no-date request) and
 * gave the count query one placeholder while passing five parameters
 * ("Parameter index out of range"). (2) The old join order summed
 * journal_lines that belonged to unposted or out-of-range entries;
 * entries are now filtered first and lines join only through matched
 * entries. The count query wraps the page query in a derived table, so
 * placeholder counts and the HAVING (any activity) row set always
 * agree. Shop isolation via {@code ledger_accounts.shop_id}; optional
 * {@code account} filter (numeric ledger_account_id, 400 on malformed
 * input).
 */
@Component
public class GlTransactionSummaryReport implements ReportFamily {

    private final ReportService reports;

    public GlTransactionSummaryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-txn-summary";
    }

    @Override
    public String reportName() {
        return "GL Transaction Summary";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountCode", "Account"),
                ReportService.Column.text("accountName", "Name"),
                ReportService.Column.money("totalDebit", "Total Debit"),
                ReportService.Column.money("totalCredit", "Total Credit"),
                ReportService.Column.money("netBalance", "Net Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();

        // Period window on posted entries.
        StringBuilder period = new StringBuilder();
        if (params.from() != null) {
            period.append(" AND j.entry_date >= ?");
            args.add(params.from());
        }
        if (params.to() != null) {
            period.append(" AND j.entry_date <= ?");
            args.add(params.to());
        }

        StringBuilder where = new StringBuilder(" WHERE a.shop_id = ?");
        args.add(reports.engines().engine().config().shopId());
        where.append(idFilter(params, "account", "a.ledger_account_id",
                args));

        // Entries first (posted + period window), then lines constrained
        // to matched entries and this account: no fan-out, no stale
        // unposted/out-of-range amounts in the SUMs.
        String fromWhere = """
                 FROM ledger_accounts a
                 LEFT JOIN journal_entries j
                       ON j.shop_id = a.shop_id
                      AND j.status = 'posted'
                """ + period + """
                 LEFT JOIN journal_lines l
                       ON l.journal_entry_id = j.journal_entry_id
                      AND l.ledger_account_id = a.ledger_account_id
                """ + where;

        String detail = """
                SELECT a.account_code AS accountCode,
                       a.name AS accountName,
                       COALESCE(SUM(l.debit), 0) AS totalDebit,
                       COALESCE(SUM(l.credit), 0) AS totalCredit,
                       COALESCE(SUM(l.debit), 0)
                       - COALESCE(SUM(l.credit), 0) AS netBalance
                """ + fromWhere + """

                 GROUP BY a.ledger_account_id
                 HAVING totalDebit != 0 OR totalCredit != 0
                 ORDER BY a.account_code
                """;

        String baseQuery = detail;
        String countQuery = "SELECT COUNT(*) FROM (" + detail + ") t";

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

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLTransactionSummarybyAccount",
                "rptGLTransactionSummarybyAccount/SubAccount",
                "rptGLTransactionSummarybyDate");
    }
}
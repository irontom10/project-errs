package net.errs.internal.reports.gl;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Balance Sheet report: legacy rptGLBalanceSheet.
 * Assets = Liabilities + Equity at a point in time.
 *
 * <p>Fix notes: two defects. (1) The previous build passed
 * {@code params.to()} through {@link List#of} (NPE — HTTP 500 empty
 * body — on the default no-date request) and gave the count query one
 * placeholder while passing three parameters ("Parameter index out of
 * range"). (2) The old join order summed journal_lines that belonged
 * to unposted or out-of-range entries; entries are now filtered first
 * and lines join only through matched entries, so SUMs reflect the
 * balance as of {@code to} exactly. The count query wraps the page
 * query in a derived table, so placeholder counts and the HAVING
 * (non-zero balance) row set always agree. Shop isolation via
 * {@code ledger_accounts.shop_id}; optional {@code account} filter
 * (numeric ledger_account_id, 400 on malformed input).
 */
@Component
public class GlBalanceSheetReport implements ReportFamily {

    private final ReportService reports;

    public GlBalanceSheetReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-balance-sheet";
    }

    @Override
    public String reportName() {
        return "GL Balance Sheet";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountType", "Type"),
                ReportService.Column.text("accountCode", "Account"),
                ReportService.Column.text("accountName", "Name"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();

        // Balance "as of" date: posted entries up to and including to.
        StringBuilder asOf = new StringBuilder();
        if (params.to() != null) {
            asOf.append(" AND j.entry_date <= ?");
            args.add(params.to());
        }

        StringBuilder where = new StringBuilder(" WHERE a.shop_id = ?");
        args.add(reports.engines().engine().config().shopId());
        where.append(idFilter(params, "account", "a.ledger_account_id",
                args));
        where.append(" AND a.account_type"
                + " IN ('asset', 'liability', 'equity')");

        // Entries first (posted + as-of window), then lines constrained
        // to matched entries and this account: no fan-out, no stale
        // unposted/out-of-range amounts in the SUMs.
        String fromWhere = """
                 FROM ledger_accounts a
                 LEFT JOIN journal_entries j
                       ON j.shop_id = a.shop_id
                      AND j.status = 'posted'
                """ + asOf + """
                 LEFT JOIN journal_lines l
                       ON l.journal_entry_id = j.journal_entry_id
                      AND l.ledger_account_id = a.ledger_account_id
                """ + where;

        String detail = """
                SELECT a.account_type AS accountType,
                       a.account_code AS accountCode,
                       a.name AS accountName,
                       COALESCE(SUM(l.debit), 0)
                       - COALESCE(SUM(l.credit), 0) AS balance
                """ + fromWhere + """

                 GROUP BY a.ledger_account_id
                 HAVING balance != 0
                 ORDER BY a.account_type, a.account_code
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
        return List.of("rptGLBalanceSheet");
    }
}
package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Sources of Funds report: legacy rptGLSourcesofFunds.
 * Summary of equity and retained earnings sources.
 *
 * <p>Posted-entry balances only (the draft-entry exclusion every
 * other GL family encodes): the previous LEFT JOIN chain joined
 * journal_lines first and filtered {@code j.status='posted'} on the
 * entries join, which kept DRAFT entry lines in the SUM. The count
 * query also ignored the {@code balance != 0} row filter, so
 * totalCount exceeded the row set and every export was rejected
 * ("(2 of 5 records)"). Count now wraps the identical inner query.
 */
@Component
public class GlSourcesOfFundsReport implements ReportFamily {

    private final ReportService reports;

    public GlSourcesOfFundsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-sources-of-funds";
    }

    @Override
    public String reportName() {
        return "GL Sources of Funds";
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
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String inner = """
                SELECT a.account_code AS accountCode,
                       a.name AS accountName,
                       (SELECT COALESCE(SUM(l.debit) - SUM(l.credit), 0)
                          FROM journal_lines l
                          JOIN journal_entries j
                            ON j.journal_entry_id = l.journal_entry_id
                           AND j.shop_id = a.shop_id
                         WHERE l.ledger_account_id = a.ledger_account_id
                           AND j.status = 'posted') AS balance
                  FROM ledger_accounts a
                 WHERE a.shop_id = ?
                   AND a.account_type = 'equity'
                """;
        
        // Count wraps the same inner query and the same non-zero
        // balance filter, so totalCount always equals the row set.
        String baseQuery = "SELECT * FROM (" + inner
                + ") sources WHERE balance != 0"
                + " ORDER BY accountCode";
        String countQuery = "SELECT COUNT(*) FROM (" + inner
                + ") sources WHERE balance != 0";
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLSourcesofFunds");
    }
}
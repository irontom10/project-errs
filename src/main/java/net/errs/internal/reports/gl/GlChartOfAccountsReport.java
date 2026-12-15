package net.errs.internal.reports.gl;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Chart of Accounts report: legacy rptGLChartofAccountsListingbyAccountType + variants.
 * Lists all accounts with balances.
 *
 * <p>Balances are posted-entry sums (the draft-entry exclusion every
 * other GL family encodes): the previous LEFT JOIN chain joined
 * journal_lines first and filtered {@code j.status='posted'} on the
 * entries join, which kept DRAFT entry lines in the balance.
 */
@Component
public class GlChartOfAccountsReport implements ReportFamily {

    private final ReportService reports;

    public GlChartOfAccountsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-chart-of-accounts";
    }

    @Override
    public String reportName() {
        return "GL Chart of Accounts";
    }

    @Override
    public String category() {
        return "GL";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountCode", "Code"),
                ReportService.Column.text("accountName", "Name"),
                ReportService.Column.text("accountType", "Type"),
                ReportService.Column.text("active", "Active"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        String baseQuery = """
                SELECT a.account_code AS accountCode,
                       a.name AS accountName,
                       a.account_type AS accountType,
                       a.active AS active,
                       (SELECT COALESCE(SUM(l.debit) - SUM(l.credit), 0)
                          FROM journal_lines l
                          JOIN journal_entries j
                            ON j.journal_entry_id = l.journal_entry_id
                           AND j.shop_id = a.shop_id
                         WHERE l.ledger_account_id = a.ledger_account_id
                           AND j.status = 'posted') AS balance
                FROM ledger_accounts a
                WHERE a.shop_id = ?
                ORDER BY a.account_code
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM ledger_accounts a
                WHERE a.shop_id = ?
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLChartofAccountsListingbyAccountType",
                "rptGLChartofAccountsListingByAcct/Sub",
                "rptGLChartofAccountsReport");
    }
}
package net.errs.internal.reports.ap;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Bank Accounts report: legacy rptBankAccountListing + rptBankAccounts.
 * Bank account listing (check-writer module reference).
 */
@Component
public class BankAccountsReport implements ReportFamily {

    private final ReportService reports;

    public BankAccountsReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "bank-accounts";
    }

    @Override
    public String reportName() {
        return "Bank Accounts";
    }

    @Override
    public String category() {
        return "AP";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("accountCode", "Account Code"),
                ReportService.Column.text("accountName", "Account Name"),
                ReportService.Column.money("balance", "Balance")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        // Bank accounts = accounts with type 'asset' and code starting with 10.
        // Balances are posted-entry sums (the draft-entry exclusion every
        // other GL family encodes): the previous LEFT JOIN chain joined
        // journal_lines first and filtered j.status='posted' on the
        // entries join, which kept DRAFT entry lines in the balance.
        String baseQuery = """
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
                  AND a.account_type = 'asset'
                  AND a.account_code LIKE '10%'
                ORDER BY a.account_code
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM ledger_accounts a
                WHERE a.shop_id = ?
                  AND a.account_type = 'asset'
                  AND a.account_code LIKE '10%'
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptBankAccountListing", "rptBankAccounts");
    }
}
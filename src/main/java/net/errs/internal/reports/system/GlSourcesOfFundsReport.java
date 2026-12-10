package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Sources of Funds report: legacy rptGLSourcesofFunds.
 * Summary of equity and retained earnings sources.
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
        
        String baseQuery = """
                SELECT a.account_code AS accountCode,
                       a.name AS accountName,
                       COALESCE(SUM(l.debit) - SUM(l.credit), 0) AS balance
                FROM ledger_accounts a
                LEFT JOIN journal_lines l ON l.ledger_account_id = a.ledger_account_id
                LEFT JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                    AND j.status = 'posted'
                WHERE a.shop_id = ?
                  AND a.account_type = 'equity'
                GROUP BY a.ledger_account_id
                HAVING balance != 0
                ORDER BY a.account_code
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM ledger_accounts a
                WHERE a.shop_id = ? AND a.account_type = 'equity'
                """;
        
        List<Object> paramsList = List.of(reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLSourcesofFunds");
    }
}
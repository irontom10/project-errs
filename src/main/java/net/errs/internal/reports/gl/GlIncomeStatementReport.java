package net.errs.internal.reports.gl;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Income Statement report: legacy rptGLIncomeStatement.
 * Revenue - Expenses = Net Income for a period.
 */
@Component
public class GlIncomeStatementReport implements ReportFamily {

    private final ReportService reports;

    public GlIncomeStatementReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-income-statement";
    }

    @Override
    public String reportName() {
        return "GL Income Statement";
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
        
        String baseQuery = """
                SELECT a.account_type AS accountType,
                       a.account_code AS accountCode,
                       a.name AS accountName,
                       COALESCE(SUM(l.debit) - SUM(l.credit), 0) AS balance
                FROM ledger_accounts a
                LEFT JOIN journal_lines l ON l.ledger_account_id = a.ledger_account_id
                LEFT JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                    AND j.status = 'posted'
                    AND (? IS NULL OR j.entry_date >= ?)
                    AND (? IS NULL OR j.entry_date <= ?)
                WHERE a.shop_id = ? AND a.account_type IN ('revenue', 'expense')
                GROUP BY a.ledger_account_id
                HAVING balance != 0
                ORDER BY a.account_type, a.account_code
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM ledger_accounts a
                WHERE a.shop_id = ? AND a.account_type IN ('revenue', 'expense')
                """;
        
        List<Object> paramsList = List.of(
                params.from(), params.from(),
                params.to(), params.to(),
                reports.engines().engine().config().shopId());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLIncomeStatement");
    }
}
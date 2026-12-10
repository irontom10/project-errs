package net.errs.internal.reports.gl;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Transaction Summary report: legacy rptGLTransactionSummary* variants.
 * Summary by account or date.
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
        
        String baseQuery = """
                SELECT a.account_code AS accountCode,
                       a.name AS accountName,
                       COALESCE(SUM(l.debit), 0) AS totalDebit,
                       COALESCE(SUM(l.credit), 0) AS totalCredit,
                       COALESCE(SUM(l.debit) - SUM(l.credit), 0) AS netBalance
                FROM ledger_accounts a
                LEFT JOIN journal_lines l ON l.ledger_account_id = a.ledger_account_id
                LEFT JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                    AND j.status = 'posted'
                    AND (? IS NULL OR j.entry_date >= ?)
                    AND (? IS NULL OR j.entry_date <= ?)
                WHERE a.shop_id = ?
                GROUP BY a.ledger_account_id
                HAVING totalDebit != 0 OR totalCredit != 0
                ORDER BY a.account_code
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM ledger_accounts a
                WHERE a.shop_id = ?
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
        return List.of("rptGLTransactionSummarybyAccount",
                "rptGLTransactionSummarybyAccount/SubAccount",
                "rptGLTransactionSummarybyDate");
    }
}
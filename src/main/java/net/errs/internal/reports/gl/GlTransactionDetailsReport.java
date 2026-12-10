package net.errs.internal.reports.gl;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL Transaction Details report: legacy rptGLTransactionDetails* variants.
 * Detailed transaction listing by account/date.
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
        
        String baseQuery = """
                SELECT j.entry_number AS entryNumber,
                       j.entry_date AS entryDate,
                       a.account_code AS accountCode,
                       COALESCE(l.description, '') AS description,
                       l.debit AS debit,
                       l.credit AS credit
                FROM journal_lines l
                JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                JOIN ledger_accounts a ON a.ledger_account_id = l.ledger_account_id
                WHERE a.shop_id = ?
                  AND j.status = 'posted'
                  AND (? IS NULL OR j.entry_date >= ?)
                  AND (? IS NULL OR j.entry_date <= ?)
                ORDER BY j.entry_date, j.entry_number, l.line_number
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM journal_lines l
                JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                JOIN ledger_accounts a ON a.ledger_account_id = l.ledger_account_id
                WHERE a.shop_id = ? AND j.status = 'posted'
                  AND (? IS NULL OR j.entry_date >= ?)
                  AND (? IS NULL OR j.entry_date <= ?)
                """;
        
        List<Object> paramsList = List.of(
                reports.engines().engine().config().shopId(),
                params.from(), params.from(),
                params.to(), params.to());
        
        return reports.executeReport(baseQuery, countQuery, paramsList, 
                params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptGLTransactionDetailsByAccount/Subaccount",
                "rptGLTransactionDetailsbyDate/Account",
                "rptGLTransactionDetailsbyDate/GL ID");
    }
}
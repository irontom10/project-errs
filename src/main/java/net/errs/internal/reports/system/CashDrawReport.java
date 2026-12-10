package net.errs.internal.reports.system;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Cash Draw report: legacy rptCashDraw.
 * Cash drawer activity summary.
 */
@Component
public class CashDrawReport implements ReportFamily {

    private final ReportService reports;

    public CashDrawReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "cash-draw";
    }

    @Override
    public String reportName() {
        return "Cash Draw";
    }

    @Override
    public String category() {
        return "System";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.date("entryDate", "Date"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.money("debit", "Debit"),
                ReportService.Column.money("credit", "Credit")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {
        
        // Cash draw = checking account activity (account code 1000)
        String baseQuery = """
                SELECT j.entry_date AS entryDate,
                       COALESCE(j.description, '') AS description,
                       l.debit AS debit,
                       l.credit AS credit
                FROM journal_lines l
                JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                JOIN ledger_accounts a ON a.ledger_account_id = l.ledger_account_id
                WHERE a.shop_id = ?
                  AND a.account_code = '1000'
                  AND j.status = 'posted'
                  AND (? IS NULL OR j.entry_date >= ?)
                  AND (? IS NULL OR j.entry_date <= ?)
                ORDER BY j.entry_date, j.entry_number
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM journal_lines l
                JOIN journal_entries j ON j.journal_entry_id = l.journal_entry_id
                JOIN ledger_accounts a ON a.ledger_account_id = l.ledger_account_id
                WHERE a.shop_id = ?
                  AND a.account_code = '1000'
                  AND j.status = 'posted'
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
        return List.of("rptCashDraw");
    }
}
package net.errs.internal.reports.gl;

import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * GL General Journal report: legacy rptGLGeneralJournal + variants.
 * Lists all journal entries in a date range.
 */
@Component
public class GlGeneralJournalReport implements ReportFamily {

    private final ReportService reports;

    public GlGeneralJournalReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "gl-general-journal";
    }

    @Override
    public String reportName() {
        return "GL General Journal";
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
                ReportService.Column.text("description", "Description"),
                ReportService.Column.text("sourceKind", "Source"),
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
                       COALESCE(j.description, '') AS description,
                       COALESCE(j.source_kind, '') AS sourceKind,
                       COALESCE(SUM(l.debit), 0) AS debit,
                       COALESCE(SUM(l.credit), 0) AS credit
                FROM journal_entries j
                LEFT JOIN journal_lines l ON l.journal_entry_id = j.journal_entry_id
                WHERE j.shop_id = ?
                  AND j.status = 'posted'
                  AND (? IS NULL OR j.entry_date >= ?)
                  AND (? IS NULL OR j.entry_date <= ?)
                GROUP BY j.journal_entry_id
                ORDER BY j.entry_date, j.entry_number
                """;
        
        String countQuery = """
                SELECT COUNT(*)
                FROM journal_entries j
                WHERE j.shop_id = ? AND j.status = 'posted'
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
        return List.of("rptGLGeneralJournal",
                "rptGLGeneralJournalAllEntries",
                "rptGLGeneralJournalReport");
    }
}
package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Canned Job List report: legacy rptCannedJobList.
 * Lists canned job templates with line counts by kind. Filters:
 * q (code/name search), activeOnly=1 (active templates only).
 */
@Component
public class CannedJobListReport implements ReportFamily {

    private final ReportService reports;

    public CannedJobListReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "canned-list";
    }

    @Override
    public String reportName() {
        return "Canned Job List";
    }

    @Override
    public String category() {
        return "Parts-Inventory";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("code", "Code"),
                ReportService.Column.text("name", "Name"),
                ReportService.Column.text("manufacturer", "Manufacturer"),
                ReportService.Column.text("model", "Model"),
                ReportService.Column.number("yearFrom", "Year From"),
                ReportService.Column.number("yearTo", "Year To"),
                ReportService.Column.number("partLines", "Part Lines"),
                ReportService.Column.number("laborLines", "Labor Lines"),
                ReportService.Column.number("active", "Active"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (InvSql.intFilter(params.filters().get("activeOnly"), 0) == 1) {
            where.append(" AND cj.active = 1");
        }
        String q = InvSql.str(params.filters().get("q"));
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim() + "%";
            where.append(" AND (cj.code LIKE ? OR cj.name LIKE ?)");
            args.add(like);
            args.add(like);
        }

        String baseQuery = """
                SELECT cj.code, cj.name, cj.manufacturer, cj.model,
                       cj.year_from AS yearFrom, cj.year_to AS yearTo,
                       (SELECT COUNT(*) FROM canned_job_lines cl
                        WHERE cl.canned_job_id = cj.canned_job_id
                          AND cl.line_kind = 'part') AS partLines,
                       (SELECT COUNT(*) FROM canned_job_lines cl
                        WHERE cl.canned_job_id = cj.canned_job_id
                          AND cl.line_kind = 'labor') AS laborLines,
                       cj.active
                FROM canned_jobs cj
                """ + where + " " + """
                ORDER BY cj.code
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCannedJobList");
    }
}
package net.errs.internal.reports.inventory;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Canned Usage report: legacy rptCannedUsage.
 *
 * <p>Per active canned job: line count and the number of distinct work
 * orders (running shop, optional date range on received date) that used
 * at least one of the job's parts (matched via work_order_parts.part_id
 * to canned_job_lines.part_id). The legacy app copies canned lines to WOs
 * without a persistent back-reference, so part-match is the documented
 * consolidation semantics for usage counts. Filters: q (code/name),
 * from/to (date range).
 */
@Component
public class CannedUsageReport implements ReportFamily {

    private final ReportService reports;

    public CannedUsageReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "canned-usage";
    }

    @Override
    public String reportName() {
        return "Canned Usage";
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
                ReportService.Column.number("lineCount", "Lines"),
                ReportService.Column.number("woUsageCount", "WOs Using"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order = SQL text order: shop id and date range inside
        // the usage subquery, then the outer q predicate.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        String usageDateClause = InvSql.dateClause(
                "wo.received_at", params.from(), params.to(), args);

        StringBuilder where = new StringBuilder(" WHERE cj.active = 1");
        String q = InvSql.str(params.filters().get("q"));
        where.append(InvSql.searchClauseAny(
                new String[] {"cj.name", "cj.code"}, q, args));

        String baseQuery = """
                SELECT cj.code, cj.name,
                       (SELECT COUNT(*) FROM canned_job_lines cl
                        WHERE cl.canned_job_id = cj.canned_job_id)
                       AS lineCount,
                       (SELECT COUNT(DISTINCT wo.work_order_id)
                        FROM canned_job_lines cl2
                        JOIN work_order_parts wop
                          ON wop.part_id = cl2.part_id
                        JOIN work_orders wo
                          ON wo.work_order_id = wop.work_order_id
                        WHERE cl2.canned_job_id = cj.canned_job_id
                          AND cl2.part_id IS NOT NULL
                          AND wo.shop_id = ?
                """ + usageDateClause + " " + """
                       ) AS woUsageCount
                FROM canned_jobs cj
                """ + where + " " + """
                ORDER BY cj.code
                """;

        return reports.executeReport(baseQuery, InvSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptCannedUsage");
    }
}
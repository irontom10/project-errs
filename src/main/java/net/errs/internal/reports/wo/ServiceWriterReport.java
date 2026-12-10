package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Service Writer report (service-writer): legacy rptServiceWriter.
 * Per-writer summary: WO count plus labor/parts/sublet/grand totals over
 * a received date range. Filters: writerId, customerId.
 */
@Component
public class ServiceWriterReport extends WoReportSupport
        implements ReportFamily {

    public ServiceWriterReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "service-writer";
    }

    @Override
    public String reportName() {
        return "Service Writer";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("writer", "Writer"),
                ReportService.Column.number("woCount", "WOs"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotal", "Parts"),
                ReportService.Column.money("subletTotal", "Sublet"),
                ReportService.Column.money("grandTotal", "Total")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = woJoins() + "\n"
                + "WHERE w.shop_id = ?\n"
                + "  AND w.deleted_at IS NULL";
        fromWhere += dateTimeRange("w.received_at", params, args);
        fromWhere += filterEqId("writerId", "w.assigned_employee_id",
                params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);

        String selectWo = """
                SELECT CONCAT(COALESCE(e.first_name, ''), ' ',
                    COALESCE(e.last_name, '')) AS writer,
                """.stripTrailing() + "\n"
                + woAmounts() + "\n"
                + fromWhere;

        String baseQuery = "SELECT t.writer AS writer, COUNT(*) AS woCount,"
                + " COALESCE(SUM(t.laborTotal), 0) AS laborTotal,"
                + " COALESCE(SUM(t.partsTotal), 0) AS partsTotal,"
                + " COALESCE(SUM(t.subletTotal), 0) AS subletTotal,"
                + " COALESCE(SUM(t.laborTotal + t.partsTotal"
                + " + t.subletTotal), 0) AS grandTotal"
                + " FROM (" + selectWo + ") t"
                + " GROUP BY t.writer ORDER BY t.writer";
        String countQuery = "SELECT COUNT(DISTINCT t.writer)"
                + " FROM (" + selectWo + ") t";
        // Dataset totals: same aggregation over all WO rows (woCount is
        // the grand WO count; money sums identical to the grouped total).
        String totalsQuery = "SELECT COUNT(*) AS woCount,"
                + " COALESCE(SUM(t.laborTotal), 0) AS laborTotal,"
                + " COALESCE(SUM(t.partsTotal), 0) AS partsTotal,"
                + " COALESCE(SUM(t.subletTotal), 0) AS subletTotal,"
                + " COALESCE(SUM(t.laborTotal + t.partsTotal"
                + " + t.subletTotal), 0) AS grandTotal"
                + " FROM (" + selectWo + ") t";

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptServiceWriter");
    }
}

package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * WO Estimate Revisions (wo-est-revisions): estimates that were converted
 * to work orders, with revision counts from the persisted estimate
 * revisions (work_order_authorizations, the ERRS home of legacy
 * tblWOEstRev — frmWOEstRevAdd writes). Consolidates
 * rptWOEstimateRevisionsSub, rptWORevisionSub, Santa Ana Diesel Est Rev
 * and Tire Depot Est Revisions (kb/12-report-matrix; legacy O7 dead
 * subreports kept reachable per family consolidation).
 */
@Component
public class WoEstRevisionsReport extends WoReportSupport
        implements ReportFamily {

    public WoEstRevisionsReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-est-revisions";
    }

    @Override
    public String reportName() {
        return "WO Estimate Revisions";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("estimateNumber", "Estimate #"),
                ReportService.Column.date("estimateDate", "Estimate Date"),
                ReportService.Column.text("estimateStatus", "Est Status"),
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("woStatus", "WO Status"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.number("revisionCount", "Revisions")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM estimates e
                JOIN work_orders w ON w.estimate_id = e.estimate_id
                JOIN customers c ON c.customer_id = e.customer_id
                LEFT JOIN assets a ON a.asset_id = e.asset_id
                WHERE e.shop_id = ?
                  AND w.deleted_at IS NULL
                """;
        fromWhere += dateTimeRange("e.created_at", params, args);
        fromWhere += filterEqId("customerId", "e.customer_id", params, args);

        String baseQuery = """
                SELECT e.estimate_number AS estimateNumber,
                       DATE(e.created_at) AS estimateDate,
                       e.status AS estimateStatus,
                       w.work_order_number AS woNumber,
                       w.status AS woStatus,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       COALESCE(a.unit_number, '') AS vehicle,
                       (SELECT COUNT(*) FROM work_order_authorizations wa
                         WHERE wa.work_order_id = w.work_order_id)
                         AS revisionCount
                """.stripTrailing() + "\n" + fromWhere
                + " ORDER BY e.created_at DESC, e.estimate_number";

        String countQuery = "SELECT COUNT(*) " + fromWhere;
        return execute(baseQuery, countQuery, null, args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptWOEstimateRevisionsSub", "rptWORevisionSub",
                "Santa Ana Diesel Est Rev", "Tire Depot Est Revisions");
    }
}

package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Deleted Work Orders (wo-deleted): legacy rptDeletedWorkOrders.
 * Soft-deleted work orders (deleted_at set) with the audit delete event
 * time when present (audit_events entity_type='work_order',
 * action='delete'). Date range applies to deleted_at.
 */
@Component
public class WoDeletedReport extends WoReportSupport implements ReportFamily {

    public WoDeletedReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "wo-deleted";
    }

    @Override
    public String reportName() {
        return "Deleted Work Orders";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.date("receivedDate", "Received"),
                ReportService.Column.date("deletedAt", "Deleted"),
                ReportService.Column.date("auditDeletedAt", "Audit Delete")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM work_orders w
                JOIN customers c ON c.customer_id = w.customer_id
                LEFT JOIN assets a ON a.asset_id = w.asset_id
                WHERE w.shop_id = ?
                  AND w.deleted_at IS NOT NULL
                """;
        fromWhere += dateTimeRange("w.deleted_at", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);

        String selectWo = """
                SELECT w.work_order_number AS woNumber,
                       w.status AS status,
                """.stripTrailing() + "\n"
                + customerVehicle() + "\n"
                + "DATE(w.received_at) AS receivedDate,\n"
                + "w.deleted_at AS deletedAt,\n"
                + "(SELECT MAX(ae.occurred_at) FROM audit_events ae\n"
                + "  WHERE ae.entity_type = 'work_order'\n"
                + "    AND ae.entity_id = w.work_order_id\n"
                + "    AND ae.action = 'delete') AS auditDeletedAt\n"
                + fromWhere;

        String baseQuery = selectWo
                + " ORDER BY w.deleted_at DESC, w.work_order_number";
        String countQuery = "SELECT COUNT(*) " + fromWhere;
        // No money columns: page totals from ReportService suffice.
        return execute(baseQuery, countQuery, null, args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptDeletedWorkOrders");
    }
}

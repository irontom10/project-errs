package net.errs.internal.reports.wo;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Sublet Detail (sublet-detail): legacy rptSubletDetail.
 * One row per sublet line: WO, vendor, description, cost and sale price.
 * Filters: received-date range, vendorId, customerId.
 */
@Component
public class SubletDetailReport extends WoReportSupport
        implements ReportFamily {

    public SubletDetailReport(ReportService reports) {
        super(reports);
    }

    @Override
    public String reportId() {
        return "sublet-detail";
    }

    @Override
    public String reportName() {
        return "Sublet Detail";
    }

    @Override
    public String category() {
        return "WO";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("woDate", "WO Date"),
                ReportService.Column.text("customer", "Customer"),
                ReportService.Column.text("vendor", "Vendor"),
                ReportService.Column.text("description", "Description"),
                ReportService.Column.money("cost", "Cost"),
                ReportService.Column.money("salePrice", "Sale Price")
        );
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        List<Object> args = new ArrayList<>();
        args.add(shopId());

        String fromWhere = """
                FROM work_order_sublets ws
                JOIN work_orders w ON w.work_order_id = ws.work_order_id
                JOIN customers c ON c.customer_id = w.customer_id
                LEFT JOIN vendors v ON v.vendor_id = ws.vendor_id
                WHERE w.shop_id = ?
                  AND w.deleted_at IS NULL
                """;
        fromWhere += dateTimeRange("w.received_at", params, args);
        fromWhere += filterEqId("vendorId", "ws.vendor_id", params, args);
        fromWhere += filterEqId("customerId", "w.customer_id", params, args);

        String baseQuery = """
                SELECT w.work_order_number AS woNumber,
                       DATE(w.received_at) AS woDate,
                       TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                           COALESCE(c.first_name, ''), ' ',
                           COALESCE(c.last_name, ''))) AS customer,
                       COALESCE(v.name, '') AS vendor,
                       ws.description AS description,
                       ws.cost AS cost,
                       ws.sale_price AS salePrice
                """.stripTrailing() + "\n" + fromWhere
                + " ORDER BY w.received_at DESC, ws.line_number";

        String countQuery = "SELECT COUNT(*) " + fromWhere;
        String totalsQuery = "SELECT COALESCE(SUM(ws.cost), 0) AS cost,"
                + " COALESCE(SUM(ws.sale_price), 0) AS salePrice"
                + " " + fromWhere;

        return execute(baseQuery, countQuery, totalsQuery, args, params,
                columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptSubletDetail");
    }
}

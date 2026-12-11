package net.errs.internal.reports.vehicle;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Vehicle Custom Sub report: legacy rptVehicleSubCustom — the
 * per-work-order vehicle information subreport (owner, vehicle,
 * VIN/engine/transmission/color, original problem, recommendations,
 * WO date received and invoice total), consolidated into one family
 * with optional {@code wo}/{@code asset}/{@code customer} filters.
 *
 * <p>Shop isolation: {@code work_orders.shop_id} (assets/customers
 * are global tables with no shop_id column).
 */
@Component
public class VehicleCustomSubReport implements ReportFamily {

    private final ReportService reports;

    public VehicleCustomSubReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "vehicle-custom-sub";
    }

    @Override
    public String reportName() {
        return "Vehicle Custom Sub";
    }

    @Override
    public String category() {
        return "Customers";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("receivedOn", "Received"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.text("licensePlate", "Plate"),
                ReportService.Column.text("vin", "VIN"),
                ReportService.Column.text("engine", "Engine"),
                ReportService.Column.text("transmission", "Trans"),
                ReportService.Column.text("color", "Color"),
                ReportService.Column.text("problem", "Original Problem"),
                ReportService.Column.text("recommendations", "Recommendations"),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.number("odometerOut", "Odo Out"),
                ReportService.Column.money("invoiceTotal", "Invoice"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order matches SQL text order: invoiceTotal
        // subquery shop id (SELECT), then the inner work_orders.shop_id
        // predicate, then the outer wo/asset/customer/date/q filters.
        List<Object> args = new ArrayList<>();
        args.add(shopId);

        StringBuilder innerWhere = new StringBuilder(" WHERE w.shop_id = ?")
                .append(" AND w.deleted_at IS NULL")
                .append(" AND (a.asset_id IS NULL OR a.deleted_at IS NULL)");
        args.add(shopId);

        StringBuilder outerWhere = new StringBuilder(" WHERE 1=1");
        Long woId = VehSql.longFilter(args, params.filters().get("wo"));
        if (woId != null) {
            outerWhere.append(" AND base.woId = ?");
        }
        Long assetId = VehSql.longFilter(args,
                params.filters().get("asset"));
        if (assetId != null) {
            outerWhere.append(" AND base.assetId = ?");
        }
        Long customerId = VehSql.longFilter(args,
                params.filters().get("customer"));
        if (customerId != null) {
            outerWhere.append(" AND base.customerId = ?");
        }
        outerWhere.append(VehSql.dateRange("base.receivedOn",
                params.from(), params.to(), args));
        outerWhere.append(VehSql.searchClauseAny(
                new String[] {"base.customerName", "base.vehicle",
                        "base.woNumber", "base.licensePlate",
                        "base.problem"},
                VehSql.str(params.filters().get("q")), args));

        String baseQuery = """
                SELECT base.woNumber, base.receivedOn, base.customerName,
                       base.vehicle, base.licensePlate, base.vin,
                       base.engine, base.transmission, base.color,
                       base.problem, base.recommendations, base.status,
                       base.odometerOut, base.invoiceTotal
                FROM (
                    SELECT w.work_order_number AS woNumber,
                           w.work_order_id AS woId,
                           w.asset_id AS assetId,
                           w.customer_id AS customerId,
                           DATE(w.received_at) AS receivedOn,
                """ + VehSql.customerName("c") + """
                           AS customerName,
                """ + VehSql.vehicleName("a") + """
                           AS vehicle,
                           COALESCE(a.license_plate, '') AS licensePlate,
                           COALESCE(a.vin, '') AS vin,
                           COALESCE(a.engine, '') AS engine,
                           COALESCE(a.transmission, '') AS transmission,
                           COALESCE(a.color, '') AS color,
                           COALESCE(w.complaint, '') AS problem,
                           COALESCE(w.recommendations, '')
                           AS recommendations,
                           w.status AS status,
                           w.odometer_out AS odometerOut,
                           (SELECT COALESCE(SUM(i.total_amount), 0)
                              FROM invoices i
                             WHERE i.work_order_id = w.work_order_id
                               AND i.shop_id = ?) AS invoiceTotal
                      FROM work_orders w
                      LEFT JOIN assets a
                        ON a.asset_id = w.asset_id
                """ + VehSql.ownerJoin("a") + """
                """ + VehSql.ownerCustomerJoin() + """
                """ + innerWhere + " " + """
                ) base
                """ + outerWhere + " " + """
                ORDER BY base.receivedOn DESC, base.woNumber
                """;

        return reports.executeReport(baseQuery, VehSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptVehicleSubCustom");
    }
}

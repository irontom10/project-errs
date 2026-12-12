package net.errs.internal.reports.vehicle;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Vehicle Service History report: legacy rptVehicleHistory +
 * rptVehicleHistoryEdit (the editable variant is consolidated — same
 * data set; edit=1 is accepted and ignored).
 *
 * <p>One row per work order of the running shop with the vehicle,
 * historical work-order customer, odometer in/out and per-WO labor/parts/invoice totals (the
 * legacy report's parts/labor detail subreports render from the same
 * work_order_parts / work_order_labor rows).
 *
 * <p>Filters: {@code asset} (asset id), {@code customer} (customer
 * id), {@code q} (customer/vehicle/plate/WO-number search), and the
 * parameter date range on the WO received date.
 *
 * <p>Shop isolation: {@code assets} and {@code customers} are global
 * (no shop_id column); rows are scoped by {@code work_orders.shop_id},
 * the legacy single-shop install semantics.
 */
@Component
public class VehicleHistoryReport implements ReportFamily {

    private final ReportService reports;

    public VehicleHistoryReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "vehicle-history";
    }

    @Override
    public String reportName() {
        return "Vehicle Service History";
    }

    @Override
    public String category() {
        return "Vehicle";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("woNumber", "WO #"),
                ReportService.Column.date("receivedOn", "Received"),
                ReportService.Column.date("completedOn", "Completed"),
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.text("licensePlate", "Plate"),
                new ReportService.Column("odometerIn", "Odo In", "number", 80, true, false),
                new ReportService.Column("odometerOut", "Odo Out", "number", 80, true, false),
                ReportService.Column.text("status", "Status"),
                ReportService.Column.money("laborTotal", "Labor"),
                ReportService.Column.money("partsTotal", "Parts"),
                ReportService.Column.money("invoiceTotal", "Invoice"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order matches SQL text order: invoiceTotal
        // subquery shop id (SELECT), then the inner work_orders.shop_id
        // predicate, then the outer date/asset/customer/q predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);

        StringBuilder innerWhere = new StringBuilder(" WHERE w.shop_id = ?")
                .append(" AND w.deleted_at IS NULL")
                .append(" AND (a.asset_id IS NULL OR a.deleted_at IS NULL)");
        args.add(shopId);

        StringBuilder outerWhere = new StringBuilder(" WHERE 1=1");
        outerWhere.append(VehSql.dateRange("base.receivedOn",
                params.from(), params.to(), args));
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
        outerWhere.append(VehSql.searchClauseAny(
                new String[] {"base.customerName", "base.vehicle",
                        "base.licensePlate", "base.woNumber"},
                VehSql.str(params.filters().get("q")), args));

        String baseQuery = """
                SELECT base.woNumber, base.receivedOn, base.completedOn,
                       base.customerName, base.vehicle, base.licensePlate,
                       base.odometerIn, base.odometerOut, base.status,
                       base.laborTotal, base.partsTotal, base.invoiceTotal
                FROM (
                    SELECT w.work_order_number AS woNumber,
                           w.work_order_id AS woId,
                           w.asset_id AS assetId,
                           w.customer_id AS customerId,
                           DATE(w.received_at) AS receivedOn,
                           DATE(w.completed_at) AS completedOn,
                """ + VehSql.customerName("c") + """
                           AS customerName,
                """ + VehSql.vehicleName("a") + """
                           AS vehicle,
                           COALESCE(a.license_plate, '') AS licensePlate,
                           w.odometer_in AS odometerIn,
                           w.odometer_out AS odometerOut,
                           w.status AS status,
                           (SELECT COALESCE(SUM(wl.actual_hours
                                    * wl.hourly_rate), 0)
                              FROM work_order_labor wl
                             WHERE wl.work_order_id = w.work_order_id)
                           AS laborTotal,
                           (SELECT COALESCE(SUM(wp.quantity
                                    * wp.unit_price), 0)
                              FROM work_order_parts wp
                             WHERE wp.work_order_id = w.work_order_id)
                           AS partsTotal,
                           (SELECT COALESCE(SUM(i.total_amount), 0)
                              FROM invoices i
                             WHERE i.work_order_id = w.work_order_id
                               AND i.shop_id = ? AND i.status <> 'void') AS invoiceTotal
                      FROM work_orders w
                      LEFT JOIN assets a
                        ON a.asset_id = w.asset_id
                      LEFT JOIN customers c ON c.customer_id = w.customer_id
                """ + innerWhere + " " + """
                ) base
                """ + outerWhere + " " + """
                ORDER BY base.receivedOn DESC, base.woNumber, base.woId
                """;

        return reports.executeReport(baseQuery, VehSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptVehicleHistory", "rptVehicleHistoryEdit");
    }
}

package net.errs.internal.reports.vehicle;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.ErrsException;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Vehicle Service Due report: legacy rptVehicleLastService ("Vehicle
 * Last Service Between") + rptVehicleNextService ("Vehicle Next
 * Service is Due Between"), consolidated via the {@code mode} filter:
 *
 * <ul>
 *   <li>{@code mode=last} (default): one row per vehicle with the last
 *       completed work order date and latest odometer in the running
 *       shop; the parameter date range filters the LAST SERVICE date.</li>
 *   <li>{@code mode=next}: adds the next due date/mileage from active
 *       {@code maintenance_reminders} rows for the vehicle; the
 *       parameter date range filters the NEXT DUE date.</li>
 * </ul>
 *
 * <p>Both modes accept {@code mileageFrom}/{@code mileageTo} filters
 * against the vehicle's latest known odometer (the legacy
 * by-mileage service-due variant).
 *
 * <p>Shop isolation: {@code work_orders.shop_id} scope (vehicles with
 * no work order in the running shop are out of scope); reminder rows
 * attach to assets already scoped this way.
 */
@Component
public class VehicleServiceDueReport implements ReportFamily {

    private final ReportService reports;

    public VehicleServiceDueReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "vehicle-service-due";
    }

    @Override
    public String reportName() {
        return "Vehicle Service Due";
    }

    @Override
    public String category() {
        return "Marketing";
    }

    @Override
    public List<ReportService.Column> columns() {
        return List.of(
                ReportService.Column.text("customerName", "Customer"),
                ReportService.Column.text("address", "Address"),
                ReportService.Column.text("city", "City"),
                ReportService.Column.text("zip", "ZIP"),
                ReportService.Column.date("customerSince", "Customer Since"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.text("licensePlate", "Plate"),
                ReportService.Column.date("lastServiceOn", "Last Service"),
                ReportService.Column.number("lastOdometer", "Odometer"),
                ReportService.Column.date("nextDueOn", "Next Due"),
                ReportService.Column.number("nextDueMileage", "Next Due Mi"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();
        String mode = String.valueOf(
                params.filters().getOrDefault("mode", "last"));
        if (!"last".equals(mode) && !"next".equals(mode)) {
            throw new ErrsException.Validation(
                    "invalid mode: " + mode + " (expected last|next)");
        }

        // Parameter order matches SQL text order: lastServiceOn
        // subquery, lastOdometer subquery, hasShopWo predicate, then
        // the outer date/mileage/q predicates.
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);
        args.add(shopId);

        StringBuilder outerWhere = new StringBuilder(" WHERE 1=1");
        if ("last".equals(mode)) {
            outerWhere.append(VehSql.dateRange(
                    "DATE(base.lastServiceOn)",
                    params.from(), params.to(), args));
        } else {
            outerWhere.append(VehSql.dateRange("base.nextDueOn",
                    params.from(), params.to(), args));
        }
        Long mileageFrom = VehSql.longFilter(args,
                params.filters().get("mileageFrom"));
        if (mileageFrom != null) {
            outerWhere.append(" AND base.lastOdometer >= ?");
        }
        Long mileageTo = VehSql.longFilter(args,
                params.filters().get("mileageTo"));
        if (mileageTo != null) {
            outerWhere.append(" AND base.lastOdometer <= ?");
        }
        outerWhere.append(VehSql.searchClauseAny(
                new String[] {"base.customerName", "base.vehicle",
                        "base.licensePlate", "base.zip"},
                VehSql.str(params.filters().get("q")), args));

        String orderBy = "last".equals(mode)
                ? "ORDER BY (base.lastServiceOn IS NULL) ASC,"
                        + " base.lastServiceOn DESC, base.customerName"
                : "ORDER BY (base.nextDueOn IS NULL) ASC,"
                        + " base.nextDueOn ASC, base.customerName";

        String baseQuery = """
                SELECT base.customerName, base.address, base.city,
                       base.zip, base.customerSince, base.vehicle,
                       base.licensePlate,
                       DATE(base.lastServiceOn) AS lastServiceOn,
                       base.lastOdometer,
                       DATE(base.nextDueOn) AS nextDueOn,
                       base.nextDueMileage
                FROM (
                    SELECT
                """ + VehSql.customerName("c") + """
                           AS customerName,
                """ + VehSql.billingAddress("c", "address_line1") + """
                           AS address,
                """ + VehSql.billingAddress("c", "city") + """
                           AS city,
                """ + VehSql.billingAddress("c", "postal_code") + """
                           AS zip,
                           c.customer_since AS customerSince,
                """ + VehSql.vehicleName("a") + """
                           AS vehicle,
                           COALESCE(a.license_plate, '') AS licensePlate,
                """ + VehSql.lastServiceOn("a") + """
                           AS lastServiceOn,
                """ + VehSql.lastOdometer("a") + """
                           AS lastOdometer,
                           (SELECT MAX(mr.next_due_on)
                              FROM maintenance_reminders mr
                             WHERE mr.asset_id = a.asset_id
                               AND mr.status = 'active') AS nextDueOn,
                           (SELECT MAX(mr2.next_due_mileage)
                              FROM maintenance_reminders mr2
                             WHERE mr2.asset_id = a.asset_id
                               AND mr2.status = 'active')
                           AS nextDueMileage
                      FROM assets a
                """ + VehSql.ownerJoin("a") + """
                """ + VehSql.ownerCustomerJoin() + """

                     WHERE a.asset_kind = 'vehicle'
                       AND a.deleted_at IS NULL
                       AND """ + VehSql.hasShopWo("a") + """

                ) base
                """ + outerWhere + " " + orderBy + "\n";

        return reports.executeReport(baseQuery, VehSql.countOf(baseQuery),
                args, params, columns());
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptVehicleLastService", "rptVehicleNextService");
    }
}

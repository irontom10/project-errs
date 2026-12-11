package net.errs.internal.reports.vehicle;

import java.util.ArrayList;
import java.util.List;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.springframework.stereotype.Component;

/**
 * Vehicle Targeting report: the seven legacy Marketing attribute
 * filters consolidated into one parameterised family (legacy
 * frmVehicleReport + qryVehicle*Is/HasAir/ManBetween/OwnerZip):
 *
 * <ul>
 *   <li>{@code make} — rptVehicleMakeIs (assets.manufacturer)</li>
 *   <li>{@code model} — rptVehicleModelIs (assets.model)</li>
 *   <li>{@code trans} — rptVehicleTransIs (assets.transmission)</li>
 *   <li>{@code axle} — rptVehicleAxelIs (legacy tblVehicles.DriveAxel
 *       has NO migrated column; matched against assets.notes free
 *       text — documented schema gap)</li>
 *   <li>{@code air} — rptVehicleHasAir (legacy tblVehicles.AirCond
 *       boolean has NO migrated column; truthy/falsy values match
 *       assets.notes against 'air' — documented schema gap)</li>
 *   <li>{@code manFrom}/{@code manTo} — rptVehicleManBetween
 *       ("Vehicle Manufactured Between"; assets.manufacture_date
 *       window)</li>
 *   <li>{@code zipFrom}/{@code zipTo} — rptVehicleOwnerZip ("Vehicle
 *       Owner Zip Code is Between"; owner billing postal_code
 *       window)</li>
 * </ul>
 *
 * <p>Rows: customer (owner), billing address, phone, customer-since,
 * vehicle and last shop service date — the legacy column set. Filters
 * combine with AND; blank values are ignored.
 *
 * <p>Shop isolation: vehicles with at least one work order in the
 * running shop ({@code work_orders.shop_id}); assets/customers are
 * global tables with no shop_id column.
 */
@Component
public class VehicleTargetingReport implements ReportFamily {

    private final ReportService reports;

    public VehicleTargetingReport(ReportService reports) {
        this.reports = reports;
    }

    @Override
    public String reportId() {
        return "vehicle-targeting";
    }

    @Override
    public String reportName() {
        return "Vehicle Targeting";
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
                ReportService.Column.text("region", "State"),
                ReportService.Column.text("zip", "ZIP"),
                ReportService.Column.text("phone", "Phone"),
                ReportService.Column.date("customerSince", "Customer Since"),
                ReportService.Column.text("vehicle", "Vehicle"),
                ReportService.Column.text("licensePlate", "Plate"),
                ReportService.Column.text("make", "Make"),
                ReportService.Column.text("model", "Model"),
                ReportService.Column.text("transmission", "Trans"),
                ReportService.Column.date("lastServiceOn", "Last Service"));
    }

    @Override
    public ReportService.ReportResult execute(
            ReportService.ReportParams params) {

        long shopId = reports.engines().engine().config().shopId();

        // Parameter order matches SQL text order: lastServiceOn
        // subquery, hasShopWo predicate, then the outer filter
        // predicates in canonical order (make, model, trans, axle,
        // air, zip range, manufacture range, q).
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(shopId);

        StringBuilder outerWhere = new StringBuilder(" WHERE 1=1");
        appendEquals(outerWhere, args, "base.make",
                params.filters().get("make"));
        appendEquals(outerWhere, args, "base.model",
                params.filters().get("model"));
        appendEquals(outerWhere, args, "base.transmission",
                params.filters().get("trans"));
        appendLike(outerWhere, args, "base.notes",
                params.filters().get("axle"));
        appendAir(outerWhere, args, params.filters().get("air"));
        appendRange(outerWhere, args, "base.zip",
                VehSql.str(params.filters().get("zipFrom")),
                VehSql.str(params.filters().get("zipTo")));
        java.time.LocalDate manFrom = VehSql.dateFilter(args,
                params.filters().get("manFrom"), "manFrom");
        if (manFrom != null) {
            outerWhere.append(" AND base.manufactureDate >= ?");
        }
        java.time.LocalDate manTo = VehSql.dateFilter(args,
                params.filters().get("manTo"), "manTo");
        if (manTo != null) {
            outerWhere.append(" AND base.manufactureDate <= ?");
        }
        outerWhere.append(VehSql.searchClauseAny(
                new String[] {"base.customerName", "base.vehicle",
                        "base.licensePlate", "base.zip"},
                VehSql.str(params.filters().get("q")), args));

        String baseQuery = """
                SELECT base.customerName, base.address, base.city,
                       base.region, base.zip, base.phone,
                       base.customerSince, base.vehicle, base.licensePlate,
                       base.make, base.model, base.transmission,
                       DATE(base.lastServiceOn) AS lastServiceOn
                FROM (
                    SELECT
                """ + VehSql.customerName("c") + """
                           AS customerName,
                """ + VehSql.billingAddress("c", "address_line1") + """
                           AS address,
                """ + VehSql.billingAddress("c", "city") + """
                           AS city,
                """ + VehSql.billingAddress("c", "region") + """
                           AS region,
                """ + VehSql.billingAddress("c", "postal_code") + """
                           AS zip,
                """ + VehSql.primaryPhone("c") + """
                           AS phone,
                           c.customer_since AS customerSince,
                """ + VehSql.vehicleName("a") + """
                           AS vehicle,
                           COALESCE(a.license_plate, '') AS licensePlate,
                           COALESCE(a.manufacturer, '') AS make,
                           COALESCE(a.model, '') AS model,
                           COALESCE(a.transmission, '') AS transmission,
                """ + VehSql.lastServiceOn("a") + """
                           AS lastServiceOn,
                           a.manufacture_date AS manufactureDate,
                           COALESCE(a.notes, '') AS notes
                      FROM assets a
                """ + VehSql.ownerJoin("a") + """
                """ + VehSql.ownerCustomerJoin() + """

                     WHERE a.asset_kind = 'vehicle'
                       AND a.deleted_at IS NULL
                       AND """ + VehSql.hasShopWo("a") + """

                ) base
                """ + outerWhere + " " + """
                ORDER BY base.make, base.model, base.customerName
                """;

        return reports.executeReport(baseQuery, VehSql.countOf(baseQuery),
                args, params, columns());
    }

    /**
     * Append an equality predicate for a non-blank trimmed filter
     * value (blank/null ignored — legacy combos left unselected).
     */
    private static void appendEquals(StringBuilder where,
            List<Object> args, String column, Object val) {
        String s = VehSql.str(val);
        if (s == null || s.isBlank()) return;
        args.add(s.trim());
        where.append(" AND ").append(column).append(" = ?");
    }

    /** Append a LIKE predicate for a non-blank trimmed filter value. */
    private static void appendLike(StringBuilder where,
            List<Object> args, String column, Object val) {
        String s = VehSql.str(val);
        if (s == null || s.isBlank()) return;
        args.add(likeValue(val));
        where.append(" AND ").append(column).append(" LIKE ?");
    }

    /** LIKE value wrapper for free-text attribute filters. */
    private static String likeValue(Object val) {
        String s = VehSql.str(val);
        return s == null ? null : "%" + s.trim() + "%";
    }

    /**
     * Air-conditioning filter: legacy boolean. Truthy values match
     * notes containing 'air'; falsy values match notes WITHOUT 'air'
     * (COALESCEd to '' so unknown notes count as no A/C); any other
     * non-blank value is matched as free text.
     */
    private static void appendAir(StringBuilder where,
            List<Object> args, Object val) {
        String s = VehSql.str(val);
        if (s == null || s.isBlank()) return;
        String t = s.trim().toLowerCase();
        if (VehSql.TRUE_VALUES.contains(t)) {
            args.add("%air%");
            where.append(" AND base.notes LIKE ?");
        } else if (VehSql.FALSE_VALUES.contains(t)) {
            args.add("%air%");
            where.append(" AND base.notes NOT LIKE ?");
        } else {
            args.add(likeValue(val));
            where.append(" AND base.notes LIKE ?");
        }
    }

    /** Append an inclusive text range (zip codes) when both bounds set. */
    private static void appendRange(StringBuilder where,
            List<Object> args, String column, String from, String to) {
        if (from != null && !from.isBlank()) {
            args.add(from.trim());
            where.append(" AND ").append(column).append(" >= ?");
        }
        if (to != null && !to.isBlank()) {
            args.add(to.trim());
            where.append(" AND ").append(column).append(" <= ?");
        }
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptVehicleMakeIs", "rptVehicleModelIs",
                "rptVehicleTransIs", "rptVehicleAxelIs",
                "rptVehicleHasAir", "rptVehicleManBetween",
                "rptVehicleOwnerZip");
    }
}

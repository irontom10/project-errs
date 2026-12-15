package net.errs.internal.reports.vehicle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineDb;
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
 * <p>Legacy rptVehicleHistory is a per-vehicle document: a Customer
 * Information block (ReportHeader) and a Vehicle Information block
 * (PageHeader) above the work-order grid, with a "Page X of Y"
 * footer. When the {@code asset} filter selects one vehicle, the
 * result carries those two blocks as {@code vehicleHeader} print
 * metadata (rendered by print.html above the grid); the paper
 * stylesheet's {@code @page} rule already prints the page footer.
 * Header fields use business identifiers only — never the raw
 * customer id (QA item 1).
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

        ReportService.ReportResult result = reports.executeReport(baseQuery,
                VehSql.countOf(baseQuery), args, params, columns());
        if (assetId != null) {
            result = withVehicleHeader(result, assetId);
        }
        return result;
    }

    /**
     * Attach the legacy per-vehicle document header (Customer
     * Information, then Vehicle Information) as {@code vehicleHeader}
     * metadata when the asset filter selects one vehicle. Empty fields
     * are omitted; a missing asset row leaves the result unchanged.
     */
    private ReportService.ReportResult withVehicleHeader(
            ReportService.ReportResult result, long assetId) {
        String sql = "SELECT " + VehSql.vehicleName("a")
                + " AS vehicleName,"
                + " a.license_plate AS licensePlate,"
                + " a.unit_number AS unitNumber, a.vin, a.engine,"
                + " a.transmission, a.color,"
                + " a.manufacture_date AS manufactureDate, a.notes,"
                + " c.company_name AS companyName,"
                + " COALESCE(c.first_name, '') AS firstName,"
                + " COALESCE(c.last_name, '') AS lastName,"
                + " " + VehSql.billingAddress("c", "address_line1")
                + " AS addressLine1,"
                + " " + VehSql.billingAddress("c", "city") + " AS city,"
                + " " + VehSql.billingAddress("c", "region") + " AS region,"
                + " " + VehSql.billingAddress("c", "postal_code")
                + " AS postalCode,"
                + " " + VehSql.primaryPhone("c") + " AS phone,"
                + " c.customer_since AS customerSince,"
                + " c.credit_limit AS creditLimit"
                + " FROM assets a"
                + " " + VehSql.ownerJoin("a")
                + " " + VehSql.ownerCustomerJoin()
                + " WHERE a.asset_id = ?";
        Map<String, Object> row = reports.engines().engine().readTx(
                conn -> EngineDb.queryRow(conn, sql, assetId));
        if (row == null) {
            return result;
        }

        // Legacy ReportHeader order: customer identity first.
        Map<String, String> customerInfo = new LinkedHashMap<>();
        put(customerInfo, "Company", row.get("companyName"));
        put(customerInfo, "Customer Name",
                str(row.get("firstName")) + " " + str(row.get("lastName")));
        put(customerInfo, "Address", row.get("addressLine1"));
        put(customerInfo, "City / State / Zip", cityStateZip(row));
        put(customerInfo, "Phone Number", row.get("phone"));
        put(customerInfo, "Customer Since", row.get("customerSince"));
        put(customerInfo, "Credit Limit", row.get("creditLimit"));

        // Legacy PageHeader order: the vehicle itself. (AirCond and
        // DriveAxel have no migrated assets column — documented gap.)
        Map<String, String> vehicleInfo = new LinkedHashMap<>();
        put(vehicleInfo, "Vehicle", row.get("vehicleName"));
        put(vehicleInfo, "License", row.get("licensePlate"));
        put(vehicleInfo, "Unit", row.get("unitNumber"));
        put(vehicleInfo, "VIN", row.get("vin"));
        put(vehicleInfo, "Engine", row.get("engine"));
        put(vehicleInfo, "Transmission", row.get("transmission"));
        put(vehicleInfo, "Color", row.get("color"));
        put(vehicleInfo, "Manufactured", row.get("manufactureDate"));
        put(vehicleInfo, "Comments", row.get("notes"));

        List<Map<String, Object>> sections = new ArrayList<>();
        if (!customerInfo.isEmpty()) {
            sections.add(section("Customer Information", customerInfo));
        }
        if (!vehicleInfo.isEmpty()) {
            sections.add(section("Vehicle Information", vehicleInfo));
        }
        if (sections.isEmpty()) {
            return result;
        }
        Map<String, Object> metadata =
                new LinkedHashMap<>(result.metadata());
        metadata.put("vehicleHeader", sections);
        return new ReportService.ReportResult(result.rows(),
                result.totals(), result.totalCount(), result.page(),
                result.size(), metadata);
    }

    private static Map<String, Object> section(String title,
            Map<String, String> fields) {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("title", title);
        section.put("fields", fields);
        return section;
    }

    private static void put(Map<String, String> fields, String label,
            Object value) {
        if (value == null) {
            return;
        }
        String s = value.toString().trim();
        if (!s.isEmpty()) {
            fields.put(label, s);
        }
    }

    private static String str(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private static String cityStateZip(Map<String, Object> row) {
        StringBuilder sb = new StringBuilder();
        for (String key : List.of("city", "region", "postalCode")) {
            String part = str(row.get(key));
            if (part.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(part);
        }
        return sb.toString();
    }

    @Override
    public List<String> legacyReportNames() {
        return List.of("rptVehicleHistory", "rptVehicleHistoryEdit");
    }
}

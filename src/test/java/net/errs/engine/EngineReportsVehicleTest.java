package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.ap.VendorListReport;
import net.errs.internal.reports.vehicle.NewCustReport;
import net.errs.internal.reports.vehicle.VehicleCustomSubReport;
import net.errs.internal.reports.vehicle.VehicleHistoryReport;
import net.errs.internal.reports.vehicle.VehicleServiceDueReport;
import net.errs.internal.reports.vehicle.VehicleTargetingReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * Vehicle + related (new-cust, vendor-list) report families: every
 * family executes against a fresh disposable shop seeded with a known
 * fixture (two vehicles with owner links, three shop work orders —
 * one with labor/parts/invoice — plus one work order, one vendor bill
 * and one vendor payment seeded for a SECOND shop that must not leak
 * in). Row counts are exact, which also proves shop isolation.
 */
class EngineReportsVehicleTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final ReportService reports = new ReportService(new EngineHolder(
            ds, shop, new StandardEnvironment(), "ALLOW", "ON_GROSS"));

    private final String suffix =
            UUID.randomUUID().toString().substring(0, 8);

    private final VehicleHistoryReport history =
            new VehicleHistoryReport(reports);
    private final VehicleServiceDueReport serviceDue =
            new VehicleServiceDueReport(reports);
    private final VehicleTargetingReport targeting =
            new VehicleTargetingReport(reports);
    private final VehicleCustomSubReport customSub =
            new VehicleCustomSubReport(reports);
    private final NewCustReport newCust = new NewCustReport(reports);
    private final VendorListReport vendorList =
            new VendorListReport(reports);

    private long shop2Id;
    private long customer2Id;
    private long customer3Id;
    private long customer4Id;
    private long asset1Id;
    private long asset2Id;
    private long laborCodeId;
    private long wo1Id;
    private long wo4Id;
    private long planId;
    private String envCustomerName;
    private String envVendorCode;
    /** DB server date — fixtures use CURDATE()/NOW(), so assertions and
     *  date-range parameters anchor here (server clock may differ from
     *  the JVM clock). */
    private LocalDate dbToday;

    @BeforeEach
    void seed() throws Exception {
        TestEnv.Handles h = env.handles();
        try (Connection c = ds.getConnection()) {
            dbToday = EngineDb.querySingle(c, "SELECT CURDATE()",
                    rs -> ((java.sql.Date) rs.getObject(1)).toLocalDate());
            envCustomerName = EngineDb.querySingle(c,
                    "SELECT company_name FROM customers WHERE customer_id = ?",
                    rs -> rs.getString(1), h.customerId());
            envVendorCode = EngineDb.querySingle(c,
                    "SELECT vendor_code FROM vendors WHERE vendor_id = ?",
                    rs -> rs.getString(1), h.vendorId());
            // Second shop: its work orders / bills must never leak into
            // the running shop's reports.
            shop2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES (?, 'USD')", "TEST SHOP2 " + suffix);

            customer2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name,"
                    + " customer_since) VALUES ('business', ?, '2000-01-01')",
                    "TEST CUST2 " + suffix);
            customer3Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name,"
                    + " customer_since) VALUES ('business', ?, CURDATE())",
                    "TEST CUST3 " + suffix);
            customer4Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name,"
                    + " customer_since) VALUES ('business', ?,"
                    + " DATE_SUB(CURDATE(), INTERVAL 400 DAY))",
                    "TEST CUST4 " + suffix);
            EngineDb.exec(c, "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, address_line1, city, region,"
                    + " postal_code) VALUES (?, 'billing', '1 Test Way',"
                    + " 'TESTVILLE', 'TS', '11111')", customer2Id);
            EngineDb.exec(c, "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, address_line1, city, region,"
                    + " postal_code) VALUES (?, 'billing', '2 Mail Way',"
                    + " 'OTHERVILLE', 'TS', '22222')", customer3Id);

            // Two test vehicles; asset2 carries the only notes free text
            // (legacy AirCond/DriveAxel have no migrated column).
            asset1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number,"
                    + " manufacturer, model, model_year, transmission,"
                    + " license_plate, manufacture_date) VALUES"
                    + " ('vehicle', ?, ?, ?, 2000, ?, ?, '2000-05-05')",
                    "TUNIT1-" + suffix, "TESTMAKE-" + suffix,
                    "TESTMODEL-" + suffix, "TESTTRANS-" + suffix,
                    "TPLATE1-" + suffix);
            asset2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number,"
                    + " manufacturer, model, model_year, transmission,"
                    + " license_plate, manufacture_date, notes) VALUES"
                    + " ('vehicle', ?, ?, ?, 1999, ?, ?, '1999-01-01',"
                    + " 'air conditioning, axle 4.10')",
                    "TUNIT2-" + suffix, "OTHERMK-" + suffix,
                    "OTHERMDL-" + suffix, "OTHERTR-" + suffix,
                    "TPLATE2-" + suffix);
            EngineDb.exec(c, "INSERT INTO asset_customer_links (asset_id,"
                    + " customer_id, relationship_kind, valid_from,"
                    + " valid_until) VALUES (?, ?, 'owner',"
                    + " '2000-01-01', NULL)", asset1Id, h.customerId());
            EngineDb.exec(c, "INSERT INTO asset_customer_links (asset_id,"
                    + " customer_id, relationship_kind, valid_from,"
                    + " valid_until) VALUES (?, ?, 'owner',"
                    + " '2000-01-01', NULL)", asset2Id, customer2Id);

            // Shop work orders: WO1 (10d ago, with labor/parts/invoice),
            // WO2 (60d ago), WO4 (asset2, 30d ago, no odometer).
            wo1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, asset_id, status, received_at,"
                    + " completed_at, odometer_in, odometer_out, complaint,"
                    + " recommendations) VALUES (?, ?, ?, ?, 'completed',"
                    + " DATE_SUB(NOW(), INTERVAL 10 DAY),"
                    + " DATE_SUB(NOW(), INTERVAL 10 DAY), 950, 1000, ?, ?)",
                    "TWOH1-" + suffix, h.shopId(), h.customerId(), asset1Id,
                    "TEST PROBLEM-" + suffix, "TEST RECO-" + suffix);
            TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, asset_id, status, received_at,"
                    + " completed_at, odometer_in, odometer_out)"
                    + " VALUES (?, ?, ?, ?, 'completed',"
                    + " DATE_SUB(NOW(), INTERVAL 60 DAY),"
                    + " DATE_SUB(NOW(), INTERVAL 60 DAY), 850, 900)",
                    "TWOH2-" + suffix, h.shopId(), h.customerId(), asset1Id);
            // Isolation trap: a recent WO for asset1 in the SECOND shop.
            // If shop scoping leaks, asset1's last service would be 5d
            // ago and the history count would be 4.
            TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, asset_id, status, received_at,"
                    + " completed_at, odometer_in, odometer_out)"
                    + " VALUES (?, ?, ?, ?, 'completed',"
                    + " DATE_SUB(NOW(), INTERVAL 5 DAY),"
                    + " DATE_SUB(NOW(), INTERVAL 5 DAY), 1040, 1050)",
                    "TWOH3-" + suffix, shop2Id, h.customerId(), asset1Id);
            wo4Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, asset_id, status, received_at,"
                    + " completed_at) VALUES (?, ?, ?, ?, 'completed',"
                    + " DATE_SUB(NOW(), INTERVAL 30 DAY),"
                    + " DATE_SUB(NOW(), INTERVAL 30 DAY))",
                    "TWOH4-" + suffix, h.shopId(), customer2Id, asset2Id);

            laborCodeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO labor_codes (code, title) VALUES (?, ?)",
                    "TVLAB-" + suffix, "Test Vehicle Labor");
            EngineDb.exec(c, "INSERT INTO work_order_labor (work_order_id,"
                    + " labor_code_id, line_number, description,"
                    + " actual_hours, hourly_rate, taxable) VALUES (?, ?,"
                    + " 1, 'diagnosis', 2, 90.00, 0)", wo1Id, laborCodeId);
            EngineDb.exec(c, "INSERT INTO work_order_parts (work_order_id,"
                    + " part_id, line_number, description, quantity,"
                    + " unit_price, unit_cost, taxable) VALUES (?, ?, 1,"
                    + " 'oil filter', 2, 10.00, 4.00, 1)",
                    wo1Id, h.partStockId());
            TestEnv.insertReturnKey(c,
                    "INSERT INTO invoices (shop_id, customer_id,"
                    + " work_order_id, invoice_number, status, issued_on,"
                    + " total_amount) VALUES (?, ?, ?, ?, 'issued',"
                    + " CURDATE(), 250.00)",
                    h.shopId(), h.customerId(), wo1Id, "TINV-" + suffix);

            // Next-service fixture: one active reminder for asset1.
            planId = TestEnv.insertReturnKey(c,
                    "INSERT INTO maintenance_plans (name, interval_days,"
                    + " interval_miles, active) VALUES (?, 90, 3000, 1)",
                    "TPLAN-" + suffix);
            EngineDb.exec(c, "INSERT INTO maintenance_reminders"
                    + " (maintenance_plan_id, asset_id, customer_id,"
                    + " last_service_at, next_due_on, next_due_mileage,"
                    + " status) VALUES (?, ?, ?, DATE_SUB(CURDATE(),"
                    + " INTERVAL 10 DAY), DATE_ADD(CURDATE(), INTERVAL 30"
                    + " DAY), 12000, 'active')", planId, asset1Id,
                    h.customerId());

            // Vendor AP activity: one posted bill + payment in the
            // running shop, one bill in the SECOND shop (isolation trap:
            // billed total must stay 100.00, not 1099.00).
            EngineDb.exec(c, "INSERT INTO vendor_bills (shop_id,"
                    + " vendor_id, vendor_invoice_number, bill_date,"
                    + " status, total_amount) VALUES (?, ?, ?, CURDATE(),"
                    + " 'posted', 100.00)",
                    h.shopId(), h.vendorId(), "TVB1-" + suffix);
            EngineDb.exec(c, "INSERT INTO vendor_payments (shop_id,"
                    + " vendor_id, amount, paid_at, payment_method)"
                    + " VALUES (?, ?, 40.00, NOW(), 'check')",
                    h.shopId(), h.vendorId());
            EngineDb.exec(c, "INSERT INTO vendor_bills (shop_id,"
                    + " vendor_id, vendor_invoice_number, bill_date,"
                    + " status, total_amount) VALUES (?, ?, ?, CURDATE(),"
                    + " 'posted', 999.00)",
                    shop2Id, h.vendorId(), "TVB2-" + suffix);
        }
    }

    private ReportService.ReportResult run(ReportFamily family,
            Map<String, Object> filters) {
        return family.execute(new ReportService.ReportParams(
                null, null, filters, 0, 100, "", "asc"));
    }

    private static void num(String expected, Object actual, String what) {
        assertEquals(0, new BigDecimal(expected)
                .compareTo(new BigDecimal(actual.toString())),
                what + ": expected " + expected + " got " + actual);
    }

    private static void rows(int expected,
            ReportService.ReportResult result, String what) {
        assertEquals(expected, result.rows().size(), what + " rows");
        assertEquals(expected, result.totalCount(), what + " totalCount");
    }

    @Test
    void vehicleHistoryShopIsolationAndTotals() {
        // WO1 + WO2 + WO4 in the running shop; the second shop's WO3
        // must not leak in.
        var r = run(history, Map.of());
        rows(3, r, "history");
        Map<String, Object> wo1 = r.rows().stream()
                .filter(x -> ("TWOH1-" + suffix).equals(x.get("woNumber")))
                .findFirst().orElseThrow();
        num("180.00", wo1.get("laborTotal"), "labor 2h @ 90");
        num("20.00", wo1.get("partsTotal"), "parts 2 @ 10");
        num("250.00", wo1.get("invoiceTotal"), "invoice total");
        assertEquals(envCustomerName,
                ((String) wo1.get("customerName")).trim(), "history cust");
        num("250.00", r.totals().get("invoiceTotal"), "invoice totals row");

        // Date range keeps only WO1 (received 10d ago).
        var dated = history.execute(new ReportService.ReportParams(
                dbToday.minusDays(20), dbToday,
                Map.of(), 0, 100, "", "asc"));
        rows(1, dated, "history dated");
        assertEquals("TWOH1-" + suffix,
                dated.rows().get(0).get("woNumber"), "dated WO");

        rows(2, run(history, Map.of("asset", String.valueOf(asset1Id))),
                "history by asset");
        rows(1, run(history, Map.of("q", "TWOH1-" + suffix)),
                "history by wo number");
        // Editable variant: same data set.
        rows(3, run(history, Map.of("edit", "1")), "history edit");
        // Malformed numeric filter is rejected (API maps to 400).
        assertThrows(ErrsException.Validation.class,
                () -> run(history, Map.of("asset", "abc")));
    }

    /**
     * QA item 2: legacy rptVehicleHistory is a per-vehicle document —
     * Customer Information + Vehicle Information header blocks above
     * the WO grid. The asset filter attaches them as print metadata;
     * without the filter (multi-vehicle listing) there is no header.
     */
    @Test
    @SuppressWarnings("unchecked")
    void vehicleHistoryPrintHeaderForSingleVehicle() {
        var r = history.execute(new ReportService.ReportParams(
                null, null, Map.of("asset", String.valueOf(asset1Id)),
                0, 100, "", "asc"));
        rows(2, r, "history asset1 header");
        List<Map<String, Object>> sections =
                (List<Map<String, Object>>) r.metadata().get("vehicleHeader");
        assertNotNull(sections, "vehicle header attached with asset filter");
        assertEquals(List.of("Customer Information", "Vehicle Information"),
                sections.stream().map(s -> s.get("title")).toList(),
                "legacy ReportHeader/PageHeader order");

        Map<String, String> customer =
                (Map<String, String>) sections.get(0).get("fields");
        assertEquals(envCustomerName, customer.get("Company"),
                "owner company from the owner link");
        assertFalse(customer.containsKey("Customer ID"),
                "header never carries the raw customer id");

        Map<String, String> vehicle =
                (Map<String, String>) sections.get(1).get("fields");
        assertEquals("TPLATE1-" + suffix, vehicle.get("License"),
                "license plate");
        assertEquals("2000 TESTMAKE-" + suffix + " TESTMODEL-" + suffix,
                vehicle.get("Vehicle"), "legacy Year Make Model label");
        assertEquals("TUNIT1-" + suffix, vehicle.get("Unit"),
                "unit number");
        assertEquals("2000-05-05", vehicle.get("Manufactured"),
                "manufacture date");

        // Multi-vehicle listing: no per-vehicle header.
        assertFalse(run(history, Map.of()).metadata()
                .containsKey("vehicleHeader"),
                "no header without the asset filter");
    }

    @Test
    void serviceDueLastAndNext() {
        // Both vehicles have shop work orders; the second shop's WO3
        // must not change asset1's last service date (10d, not 5d).
        var last = run(serviceDue, Map.of());
        rows(2, last, "service-due last");
        Map<String, Object> asset1 = last.rows().stream()
                .filter(x -> ("TPLATE1-" + suffix).equals(x.get("licensePlate")))
                .findFirst().orElseThrow();
        assertEquals(dbToday.minusDays(10).toString(),
                asset1.get("lastServiceOn"), "last service date");
        num("1000", asset1.get("lastOdometer"), "last odometer");

        // Last-service date window keeps only asset1 (10d, not 30d/60d).
        var dated = serviceDue.execute(new ReportService.ReportParams(
                dbToday.minusDays(20), dbToday,
                Map.of(), 0, 100, "", "asc"));
        rows(1, dated, "service-due last dated");

        // Mileage window: asset2 has no odometer (NULL), so it drops out.
        rows(1, run(serviceDue, Map.of("mileageFrom", "999")),
                "service-due mileage");

        // Next-service mode: both vehicles listed; the date window and
        // reminder data come from maintenance_reminders.
        var next = run(serviceDue, Map.of("mode", "next"));
        rows(2, next, "service-due next");
        var nextDated = serviceDue.execute(new ReportService.ReportParams(
                dbToday, null, Map.of("mode", "next"),
                0, 100, "", "asc"));
        rows(1, nextDated, "service-due next dated");
        Map<String, Object> nextRow = nextDated.rows().get(0);
        assertEquals("TPLATE1-" + suffix, nextRow.get("licensePlate"),
                "next due vehicle");
        assertEquals(dbToday.plusDays(30).toString(),
                nextRow.get("nextDueOn"), "next due date");
        num("12000", nextRow.get("nextDueMileage"), "next due mileage");

        assertThrows(ErrsException.Validation.class,
                () -> run(serviceDue, Map.of("mode", "bogus")));
        assertThrows(ErrsException.Validation.class,
                () -> run(serviceDue, Map.of("mileageFrom", "abc")));
    }

    @Test
    void targetingAttributeFilters() {
        // Both vehicles are in scope (each has a shop work order).
        rows(2, run(targeting, Map.of()), "targeting all");

        rows(1, run(targeting, Map.of("make", "TESTMAKE-" + suffix)),
                "make is");
        rows(1, run(targeting, Map.of("model", "TESTMODEL-" + suffix)),
                "model is");
        rows(1, run(targeting, Map.of("trans", "TESTTRANS-" + suffix)),
                "trans is");
        rows(1, run(targeting, Map.of("q", "OTHERMDL-" + suffix,
                "make", "OTHERMK-" + suffix)), "make/model combo");

        // Legacy DriveAxel has no migrated column: axle matches notes.
        rows(1, run(targeting, Map.of("axle", "4.10")), "axle is");
        rows(0, run(targeting, Map.of("axle", "3.21")), "axle miss");

        // Legacy AirCond boolean has no migrated column: truthy/falsy
        // match against notes.
        rows(1, run(targeting, Map.of("air", "yes")), "has air");
        rows(1, run(targeting, Map.of("air", "no")), "no air");

        // Owner ZIP window: only customer2 (11111) has a billing ZIP in
        // range; the TestEnv customer has no address at all.
        rows(1, run(targeting, Map.of("zipFrom", "10000",
                "zipTo", "20000")), "owner zip");
        rows(0, run(targeting, Map.of("zipFrom", "90000")),
                "owner zip miss");

        // Manufactured-between window on assets.manufacture_date.
        rows(1, run(targeting, Map.of("manFrom", "2000-01-01",
                "manTo", "2000-12-31")), "manufactured between");
        rows(0, run(targeting, Map.of("manFrom", "2001-01-01")),
                "manufactured miss");

        assertThrows(ErrsException.Validation.class,
                () -> run(targeting, Map.of("manFrom", "not-a-date")));
    }

    @Test
    void customSubAndNewCust() {
        // Three shop work orders; WO3 (second shop) excluded.
        var s = run(customSub, Map.of());
        rows(3, s, "custom-sub");
        Map<String, Object> wo1 = s.rows().stream()
                .filter(x -> ("TWOH1-" + suffix).equals(x.get("woNumber")))
                .findFirst().orElseThrow();
        assertEquals("TEST PROBLEM-" + suffix, wo1.get("problem"),
                "problem text");
        assertEquals("TEST RECO-" + suffix, wo1.get("recommendations"),
                "recommendations");
        num("250.00", wo1.get("invoiceTotal"), "sub invoice total");

        rows(1, run(customSub, Map.of("wo", String.valueOf(wo1Id))),
                "custom-sub by wo");
        rows(1, run(customSub, Map.of("asset", String.valueOf(asset2Id))),
                "custom-sub by asset");
        var dated = customSub.execute(new ReportService.ReportParams(
                dbToday.minusDays(20), dbToday,
                Map.of(), 0, 100, "", "asc"));
        rows(1, dated, "custom-sub dated");
        assertThrows(ErrsException.Validation.class,
                () -> run(customSub, Map.of("wo", "abc")));

        // New customers in the last 30 days: customer3 (since = today).
        // customer2 (2000) and customer4 (400d) drop out. The q filter
        // keeps the assertion exact on this shared disposable DB.
        var recent = newCust.execute(new ReportService.ReportParams(
                dbToday.minusDays(30), dbToday,
                Map.of("q", suffix), 0, 100, "", "asc"));
        rows(1, recent, "new cust window");
        assertEquals("TEST CUST3 " + suffix,
                recent.rows().get(0).get("companyName"),
                "new cust window row");

        // Customer-since fallback: the TestEnv customer has no
        // customer_since, so DATE(created_at) (today) puts it in the
        // same window.
        var fallback = newCust.execute(new ReportService.ReportParams(
                dbToday.minusDays(30), dbToday,
                Map.of("q", envCustomerName), 0, 100, "", "asc"));
        rows(1, fallback, "new cust since fallback");
        assertEquals(envCustomerName,
                fallback.rows().get(0).get("companyName"),
                "fallback row company");

        // Older window: only customer4 (since 400d ago).
        var old = newCust.execute(new ReportService.ReportParams(
                dbToday.minusDays(500),
                dbToday.minusDays(300),
                Map.of("q", suffix), 0, 100, "", "asc"));
        rows(1, old, "new cust old window");
        assertEquals("TEST CUST4 " + suffix,
                old.rows().get(0).get("companyName"), "old window row");

        rows(1, run(newCust, Map.of("q", "TEST CUST3 " + suffix)),
                "new cust single");
    }

    @Test
    void vendorListShopScopedMoney() {
        var r = run(vendorList, Map.of("q", envVendorCode));
        rows(1, r, "vendor-list");
        Map<String, Object> row = r.rows().get(0);
        num("1", row.get("billCount"), "bill count");
        // The second shop's 999.00 bill must not leak in.
        num("100.00", row.get("billedTotal"), "billed total");
        num("40.00", row.get("paidTotal"), "paid total");
        num("60.00", row.get("balance"), "balance");
        num("100.00", r.totals().get("billedTotal"), "billed totals row");

        rows(1, run(vendorList, Map.of("q", envVendorCode,
                "active", "1")), "vendor-list active");
        assertThrows(ErrsException.Validation.class,
                () -> run(vendorList, Map.of("active", "abc")));
    }

    @Test
    void legacyNameCoverageRegister() {
        List<ReportFamily> families = List.of(history, serviceDue,
                targeting, customSub, newCust, vendorList);
        Set<String> covered = new LinkedHashSet<>();
        for (ReportFamily f : families) {
            covered.addAll(f.legacyReportNames());
        }
        // Exactly the 14 legacy names in scope, no duplicates, no more.
        assertEquals(Set.of(
                "rptVehicleHistory", "rptVehicleHistoryEdit",
                "rptVehicleLastService", "rptVehicleNextService",
                "rptVehicleMakeIs", "rptVehicleModelIs",
                "rptVehicleTransIs", "rptVehicleAxelIs",
                "rptVehicleHasAir", "rptVehicleManBetween",
                "rptVehicleOwnerZip", "rptVehicleSubCustom",
                "rptNewCust", "rptVendorList"), covered);
        assertEquals(14, covered.size(), "no duplicate legacy coverage");
        assertEquals(List.of("vehicle-history", "vehicle-service-due",
                "vehicle-targeting", "vehicle-custom-sub", "new-cust",
                "vendor-list"),
                families.stream().map(ReportFamily::reportId).toList(),
                "report ids match the matrix ERRS routes");
    }

    @AfterEach
    void closeFixtures() throws Exception {
        // fx-fix-fixture-hygiene: env closure first, then this class's
        // second shop, three fixture customers, two vehicles and the
        // labor code (global fixtures the env closure cannot see).
        TestEnv.closeAll(env);
        TestEnv.deleteShopFixtures(ds, shop2Id);
        TestEnv.deleteCustomerFixtures(ds, customer2Id, customer3Id,
                customer4Id);
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM asset_customer_links WHERE"
                    + " asset_id IN (?, ?)", asset1Id, asset2Id);
            EngineDb.exec(c, "DELETE FROM assets WHERE asset_id IN (?, ?)",
                    asset1Id, asset2Id);
            EngineDb.exec(c, "DELETE FROM canned_job_lines WHERE"
                    + " labor_code_id = ?", laborCodeId);
            EngineDb.exec(c, "DELETE FROM labor_prices WHERE"
                    + " labor_code_id = ?", laborCodeId);
            EngineDb.exec(c, "DELETE FROM labor_codes WHERE"
                    + " labor_code_id = ?", laborCodeId);
        }
    }
}

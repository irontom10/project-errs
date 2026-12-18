package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.TestEnv;
import net.errs.internal.inventory.InventoryService;
import net.errs.internal.labor.LaborService;
import net.errs.internal.parts.PartService;
import net.errs.internal.vehicle.VehicleService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** The dev instance serves one shop of the multi-shop population:
 *  child/aggregate queries that reach shop-owned rows through shared
 *  keys (assets, employees, parts, purchase orders) must scope them to
 *  the serving shop. Each test plants one row for the serving shop and
 *  one for a FOREIGN SHOP THE TEST PLANTS ITSELF (TestEnv.newEnv —
 *  random shop id, TEST-prefixed tokens, seeded chart, FK-safe
 *  close()) and asserts only the serving shop's row surfaces. No
 *  ambient foreign-shop rows are read (fx-fix-scoping-tests): the
 *  class passes on any DB state, including single-shop. Every planted
 *  row is deleted by {@link #cleanUp}. */
@SpringBootTest
@ActiveProfiles("dev")
class ShopScopingTest {

    @Autowired
    DataSource ds;
    @Autowired
    VehicleService vehicles;
    @Autowired
    PartService parts;
    @Autowired
    LaborService labor;
    @Autowired
    InventoryService inventory;
    @Autowired
    ShopContext shopContext;

    // Planted fixture ids. @AfterEach deletes everything the class
    // planted: foreign shops via the TestEnv closure (which also
    // removes the serving-shop work orders / purchase orders that
    // hang off the env's customer / vendor fixtures — those closures
    // are cross-shop), global rows (assets, plans, locations, the
    // planted employee) by id.
    private final List<TestEnv.Env> foreignEnvs = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
    private final List<Long> partIds = new ArrayList<>();
    private final List<Long> locationIds = new ArrayList<>();
    private final List<Long> planIds = new ArrayList<>();
    private final List<Long> employeeIds = new ArrayList<>();

    private long shop() {
        return shopContext.shopId();
    }

    /** A foreign shop planted for this test: random id plus customer /
     *  vendor / part fixtures the serving-shop rows below hang off.
     *  Closed (FK-safe, idempotent) by {@link #cleanUp}. */
    private TestEnv.Env plantForeignShop() {
        TestEnv.Env env = TestEnv.newEnv();
        foreignEnvs.add(env);
        return env;
    }

    private long insert(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private void exec(Connection c, String sql, Object... args)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long asset() throws Exception {
        long id = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", "TESTSC-" + System.nanoTime());
        assetIds.add(id);
        return id;
    }

    /** Planted employee: the rollup test needs no ambient employee
     *  population and leaves no labor-line backlog between runs (the
     *  old ambient query consumed one line-less employee per run). */
    private long employee() throws Exception {
        long id = insert("INSERT INTO employees (employee_code, first_name,"
                + " last_name) VALUES (?, 'Test', 'Employee')",
                "TESTEMP-" + System.nanoTime());
        employeeIds.add(id);
        return id;
    }

    /** Fresh stock location with a unique TEST code — never reuses an
     *  ambient location, so the fixture is identifiable and deletable.
     *  Serving-shop locations are recorded for {@link #cleanUp};
     *  foreign-shop ones go with the env closure. */
    private long location(long shopId) throws Exception {
        return insert("INSERT INTO stock_locations (shop_id, code,"
                + " description) VALUES (?, ?, 'scope fixture')",
                shopId, "TESTSCP-" + System.nanoTime());
    }

    private long wo(String number, long shopId, long assetId,
            long customerId) throws Exception {
        return insert("INSERT INTO work_orders (work_order_number,"
                + " shop_id, customer_id, asset_id, status)"
                + " VALUES (?, ?, ?, ?, 'open')",
                number, shopId, customerId, assetId);
    }

    @AfterEach
    void cleanUp() throws Exception {
        // Parts FIRST: their closure removes the inventory movements
        // and purchase_order_lines that the foreign / vendor closures
        // below must delete their PO parents against (FK-safe order).
        try (Connection c = ds.getConnection()) {
            for (long id : partIds) {
                TestEnv.deletePartFixtures(c, id);
            }
            // Foreign closure: it removes the foreign shop's WOs /
            // locations / POs / reminders AND the serving-shop work
            // orders and purchase orders that hang off the env's
            // customer / vendor fixtures.
            TestEnv.closeAll(foreignEnvs.toArray(new TestEnv.Env[0]));
            foreignEnvs.clear();
            for (long id : planIds) {
                exec(c, "DELETE FROM maintenance_reminders"
                        + " WHERE maintenance_plan_id = ?", id);
                exec(c, "DELETE FROM maintenance_plans"
                        + " WHERE maintenance_plan_id = ?", id);
            }
            for (long id : locationIds) {
                exec(c, "DELETE FROM stock_locations"
                        + " WHERE stock_location_id = ?", id);
            }
            for (long id : employeeIds) {
                exec(c, "DELETE FROM work_order_labor"
                        + " WHERE employee_id = ?", id);
                exec(c, "DELETE FROM employees WHERE employee_id = ?", id);
            }
            for (long id : assetIds) {
                exec(c, "DELETE FROM assets WHERE asset_id = ?", id);
            }
        }
        planIds.clear();
        locationIds.clear();
        partIds.clear();
        employeeIds.clear();
        assetIds.clear();
    }

    @Test
    void vehicleHistoryAndRemindersStayInShop() throws Exception {
        TestEnv.Env foreign = plantForeignShop();
        long other = foreign.handles().shopId();
        long customerId = foreign.handles().customerId();
        long assetId = asset();
        String nServing = "TESTSC-" + System.nanoTime();
        wo(nServing, shop(), assetId, customerId);
        wo("TESTSC-" + System.nanoTime(), other, assetId, customerId);

        long plan = insert(
                "INSERT INTO maintenance_plans (name, interval_days, shop_id)"
                + " VALUES (?, 30, ?)", "TESTPlan-" + System.nanoTime(),
                shop());
        planIds.add(plan);
        insert("INSERT INTO maintenance_reminders (maintenance_plan_id,"
                + " asset_id, shop_id, status) VALUES (?, ?, ?, 'active')",
                plan, assetId, shop());
        insert("INSERT INTO maintenance_reminders (maintenance_plan_id,"
                + " asset_id, shop_id, status) VALUES (?, ?, ?, 'active')",
                plan, assetId, other);

        var history = vehicles.serviceHistory(assetId);
        assertEquals(1, history.size(),
                "another shop's WO must not leak into service history");
        assertEquals(nServing, history.get(0).get("number"));
        assertEquals(1, vehicles.reminders(assetId).size(),
                "another shop's reminder must not leak");
    }

    @Test
    void partMovementsStayInShop() throws Exception {
        TestEnv.Env foreign = plantForeignShop();
        long other = foreign.handles().shopId();
        long partId = insert(
                "INSERT INTO parts (part_number, description)"
                + " VALUES (?, 'scope movements')",
                "TESTSCP-" + System.nanoTime());
        partIds.add(partId);
        long locServing = location(shop());
        locationIds.add(locServing);
        long locOther = location(other);
        String refServing = "TESTM-" + System.nanoTime();
        String refOther = "TESTM-" + System.nanoTime();
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " reference) VALUES (?, ?, 5, 'adjustment', ?)",
                partId, locServing, refServing);
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " reference) VALUES (?, ?, 7, 'adjustment', ?)",
                partId, locOther, refOther);

        var rows = parts.movements(partId, 50);
        assertEquals(1, rows.size(),
                "movements of another shop's location must not leak");
        assertEquals(refServing, rows.get(0).reference());
    }

    @Test
    void employeeRateRollupStaysInShop() throws Exception {
        TestEnv.Env foreign = plantForeignShop();
        long other = foreign.handles().shopId();
        long customerId = foreign.handles().customerId();
        long employeeId = employee();
        long assetId = asset();
        long woServing = wo("TESTSC-" + System.nanoTime(), shop(),
                assetId, customerId);
        long woOther = wo("TESTSC-" + System.nanoTime(), other,
                assetId, customerId);
        insert("INSERT INTO work_order_labor (work_order_id, employee_id,"
                + " line_number, description, hourly_rate, estimated_hours)"
                + " VALUES (?, ?, 1, 'scope labor', 40, 1)",
                woServing, employeeId);
        insert("INSERT INTO work_order_labor (work_order_id, employee_id,"
                + " line_number, description, hourly_rate, estimated_hours)"
                + " VALUES (?, ?, 1, 'scope labor', 90, 1)",
                woOther, employeeId);

        LaborService.EmployeeRow row = labor.employees().stream()
                .filter(r -> r.employeeId() == employeeId)
                .findFirst().orElseThrow();
        assertEquals(1, row.laborLines(),
                "another shop's labor line must not count");
        assertEquals(0, row.maxRate().compareTo(new BigDecimal("40")),
                "rate stats must cover only this shop's work orders");
    }

    @Test
    void onOrderReceivedStaysInShop() throws Exception {
        TestEnv.Env foreign = plantForeignShop();
        long other = foreign.handles().shopId();
        long vendorId = foreign.handles().vendorId();
        long partId = insert(
                "INSERT INTO parts (part_number, description,"
                + " reorder_quantity, stock_item)"
                + " VALUES (?, 'scope on-order', 2, TRUE)",
                "TESTSCP2-" + System.nanoTime());
        partIds.add(partId);
        String locCode = "TESTSCP-" + System.nanoTime();
        long locServing = insert("INSERT INTO stock_locations (shop_id,"
                + " code, description) VALUES (?, ?, 'scope fixture')",
                shop(), locCode);
        locationIds.add(locServing);
        long locOther = location(other);
        long poServing = insert("INSERT INTO purchase_orders (shop_id,"
                + " vendor_id, purchase_order_number, status)"
                + " VALUES (?, ?, ?, 'ordered')",
                shop(), vendorId, "TESTPO-" + System.nanoTime());
        long poOther = insert("INSERT INTO purchase_orders (shop_id,"
                + " vendor_id, purchase_order_number, status)"
                + " VALUES (?, ?, ?, 'ordered')",
                other, vendorId, "TESTPO-" + System.nanoTime());
        long polServing = insert("INSERT INTO purchase_order_lines"
                + " (purchase_order_id, line_number, part_id, description,"
                + " quantity_ordered, unit_cost) VALUES (?, 1, ?, 'scope',"
                + " 3, 1)", poServing, partId);
        long polOther = insert("INSERT INTO purchase_order_lines"
                + " (purchase_order_id, line_number, part_id, description,"
                + " quantity_ordered, unit_cost) VALUES (?, 1, ?, 'scope',"
                + " 4, 1)", poOther, partId);
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " purchase_order_line_id) VALUES (?, ?, 3, 'receipt', ?)",
                partId, locServing, polServing);
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " purchase_order_line_id) VALUES (?, ?, 4, 'receipt', ?)",
                partId, locOther, polOther);

        InventoryService.OnOrderRow row = inventory.onOrder().stream()
                .filter(r -> r.partId() == partId
                        && locCode.equals(r.locationCode()))
                .findFirst().orElseThrow();
        assertEquals(0, row.received().compareTo(new BigDecimal("3")),
                "received must count only this shop's open PO lines");
    }
}
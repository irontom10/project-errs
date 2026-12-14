package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import net.errs.internal.inventory.InventoryService;
import net.errs.internal.labor.LaborService;
import net.errs.internal.parts.PartService;
import net.errs.internal.vehicle.VehicleService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** The dev instance serves shop 363 of a multi-shop population:
 *  child/aggregate queries that reach shop-owned rows through shared
 *  keys (assets, employees, parts, purchase orders) must scope them to
 *  the serving shop. Each test plants one row for the serving shop and
 *  one for shop 365 and asserts only the serving shop's row surfaces. */
@SpringBootTest
@ActiveProfiles("dev")
class ShopScopingTest {

    private static final long SHOP = 363L;
    private static final long OTHER = 365L;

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

    private long minId(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long locationOf(long shopId, String code) throws Exception {
        Long id = null;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT stock_location_id FROM stock_locations"
                     + " WHERE shop_id = ? ORDER BY stock_location_id"
                     + " LIMIT 1")) {
            ps.setLong(1, shopId);
            try (ResultSet rs = ps.executeQuery()) {
                id = rs.next() ? rs.getLong(1) : null;
            }
        }
        return id != null ? id : insert(
                "INSERT INTO stock_locations (shop_id, code, description)"
                + " VALUES (?, ?, 'scope fixture')", shopId, code);
    }

    private long asset() throws Exception {
        return insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", "SC-" + System.nanoTime());
    }

    private long wo(String number, long shopId, long assetId)
            throws Exception {
        return insert("INSERT INTO work_orders (work_order_number,"
                + " shop_id, customer_id, asset_id, status)"
                + " VALUES (?, ?, ?, ?, 'open')",
                number, shopId,
                minId("SELECT MIN(customer_id) FROM customers"), assetId);
    }

    @Test
    void vehicleHistoryAndRemindersStayInShop() throws Exception {
        long assetId = asset();
        String n363 = "SCH363-" + System.nanoTime();
        wo(n363, SHOP, assetId);
        wo("SCH365-" + System.nanoTime(), OTHER, assetId);

        long plan363 = insert(
                "INSERT INTO maintenance_plans (name, interval_days, shop_id)"
                + " VALUES (?, 30, ?)", "ScopePlan-" + System.nanoTime(),
                SHOP);
        insert("INSERT INTO maintenance_reminders (maintenance_plan_id,"
                + " asset_id, shop_id, status) VALUES (?, ?, ?, 'active')",
                plan363, assetId, SHOP);
        insert("INSERT INTO maintenance_reminders (maintenance_plan_id,"
                + " asset_id, shop_id, status) VALUES (?, ?, ?, 'active')",
                plan363, assetId, OTHER);

        var history = vehicles.serviceHistory(assetId);
        assertEquals(1, history.size(),
                "another shop's WO must not leak into service history");
        assertEquals(n363, history.get(0).get("number"));
        assertEquals(1, vehicles.reminders(assetId).size(),
                "another shop's reminder must not leak");
    }

    @Test
    void partMovementsStayInShop() throws Exception {
        long partId = insert(
                "INSERT INTO parts (part_number, description)"
                + " VALUES (?, 'scope movements')",
                "SCP-" + System.nanoTime());
        long loc363 = locationOf(SHOP, "SCP363-" + System.nanoTime());
        long loc365 = locationOf(OTHER, "SCP365-" + System.nanoTime());
        String ref363 = "M363-" + System.nanoTime();
        String ref365 = "M365-" + System.nanoTime();
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " reference) VALUES (?, ?, 5, 'adjustment', ?)",
                partId, loc363, ref363);
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " reference) VALUES (?, ?, 7, 'adjustment', ?)",
                partId, loc365, ref365);

        var rows = parts.movements(partId, 50);
        assertEquals(1, rows.size(),
                "movements of another shop's location must not leak");
        assertEquals(ref363, rows.get(0).reference());
    }

    @Test
    void employeeRateRollupStaysInShop() throws Exception {
        // An employee without existing labor lines: the count must be
        // exactly the fixture's serving-shop line afterwards.
        long employeeId;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT e.employee_id FROM employees e"
                     + " WHERE NOT EXISTS (SELECT 1 FROM work_order_labor wl"
                     + " WHERE wl.employee_id = e.employee_id)"
                     + " ORDER BY e.employee_id LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), "an employee without labor lines exists");
            employeeId = rs.getLong(1);
        }
        long assetId = asset();
        long wo363 = wo("SCR363-" + System.nanoTime(), SHOP, assetId);
        long wo365 = wo("SCR365-" + System.nanoTime(), OTHER, assetId);
        insert("INSERT INTO work_order_labor (work_order_id, employee_id,"
                + " line_number, description, hourly_rate, estimated_hours)"
                + " VALUES (?, ?, 1, 'scope labor', 40, 1)",
                wo363, employeeId);
        insert("INSERT INTO work_order_labor (work_order_id, employee_id,"
                + " line_number, description, hourly_rate, estimated_hours)"
                + " VALUES (?, ?, 1, 'scope labor', 90, 1)",
                wo365, employeeId);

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
        long partId = insert(
                "INSERT INTO parts (part_number, description,"
                + " reorder_quantity, stock_item)"
                + " VALUES (?, 'scope on-order', 2, TRUE)",
                "SCP2-" + System.nanoTime());
        long loc363 = locationOf(SHOP, "SCP363B-" + System.nanoTime());
        long loc365 = locationOf(OTHER, "SCP365B-" + System.nanoTime());
        long vendorId = minId("SELECT MIN(vendor_id) FROM vendors");
        long po363 = insert("INSERT INTO purchase_orders (shop_id,"
                + " vendor_id, purchase_order_number, status)"
                + " VALUES (?, ?, ?, 'ordered')",
                SHOP, vendorId, "SCPO363-" + System.nanoTime());
        long po365 = insert("INSERT INTO purchase_orders (shop_id,"
                + " vendor_id, purchase_order_number, status)"
                + " VALUES (?, ?, ?, 'ordered')",
                OTHER, vendorId, "SCPO365-" + System.nanoTime());
        long pol363 = insert("INSERT INTO purchase_order_lines"
                + " (purchase_order_id, line_number, part_id, description,"
                + " quantity_ordered, unit_cost) VALUES (?, 1, ?, 'scope',"
                + " 3, 1)", po363, partId);
        long pol365 = insert("INSERT INTO purchase_order_lines"
                + " (purchase_order_id, line_number, part_id, description,"
                + " quantity_ordered, unit_cost) VALUES (?, 1, ?, 'scope',"
                + " 4, 1)", po365, partId);
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " purchase_order_line_id) VALUES (?, ?, 3, 'receipt', ?)",
                partId, loc363, pol363);
        insert("INSERT INTO inventory_movements (part_id,"
                + " stock_location_id, quantity_change, movement_kind,"
                + " purchase_order_line_id) VALUES (?, ?, 4, 'receipt', ?)",
                partId, loc365, pol365);

        InventoryService.OnOrderRow row = inventory.onOrder().stream()
                .filter(r -> r.partId() == partId)
                .findFirst().orElseThrow();
        assertEquals(0, row.received().compareTo(new BigDecimal("3")),
                "received must count only this shop's open PO lines");
    }
}
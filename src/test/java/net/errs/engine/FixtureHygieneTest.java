package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.Test;

/**
 * fx-fix-fixture-hygiene: the fixture-leak contract. Every row a
 * {@link TestEnv#newEnv()} env plants must be removable by
 * {@link Env#close()} in FK-safe order, and the closure must be
 * idempotent and blind to fixtures a parallel lane planted. The
 * disposable DB's shared pools (customers, shops) only stop growing
 * when every consumer closes its envs — this test pins the behavior
 * the ~30 newEnv() consumers wire into their @AfterEach.
 */
class FixtureHygieneTest {

    private static long count(String sql) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection()) {
            Long n = EngineDb.querySingle(c, sql, rs -> rs.getLong(1));
            return n == null ? 0 : n;
        }
    }

    @Test
    void envCloseRemovesEverythingTheEnvPlanted() throws Exception {
        Env env = TestEnv.newEnv();
        Handles h = env.handles();
        // Engine fixture hanging off the env customer: a WO with one
        // part line (which posts an inventory movement).
        long wo = env.engine().workOrders().createWo("HYG-WO",
                h.customerId(), null, null, null, false,
                "hygiene probe", null);
        env.engine().workOrders().addPart(wo, h.partStockId(), null,
                "hygiene part", BigDecimal.ONE, new BigDecimal("10.00"),
                new BigDecimal("4.00"), BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, true, false);

        // Alive: the planted rows exist.
        assertEquals(1, count("SELECT COUNT(*) FROM shops WHERE shop_id = "
                + h.shopId()), "shop planted");
        assertEquals(1, count("SELECT COUNT(*) FROM customers WHERE"
                + " customer_id = " + h.customerId()), "customer planted");
        assertEquals(1, count("SELECT COUNT(*) FROM work_orders WHERE"
                + " work_order_id = " + wo), "WO planted");
        assertTrue(count("SELECT COUNT(*) FROM inventory_movements WHERE"
                + " work_order_part_id IN (SELECT work_order_part_id FROM"
                + " work_order_parts WHERE work_order_id = " + wo + ")")
                >= 1, "movement planted");

        env.close();

        // Closed: the env's own rows are gone, in FK-safe order.
        assertEquals(0, count("SELECT COUNT(*) FROM shops WHERE shop_id = "
                + h.shopId()), "shop removed");
        assertEquals(0, count("SELECT COUNT(*) FROM stock_locations WHERE"
                + " shop_id = " + h.shopId()), "location removed");
        assertEquals(0, count("SELECT COUNT(*) FROM ledger_accounts WHERE"
                + " shop_id = " + h.shopId()), "accounts removed");
        assertEquals(0, count("SELECT COUNT(*) FROM work_orders WHERE"
                + " work_order_id = " + wo), "WO removed");
        assertEquals(0, count("SELECT COUNT(*) FROM customers WHERE"
                + " customer_id = " + h.customerId()), "customer removed");
        assertEquals(0, count("SELECT COUNT(*) FROM vendors WHERE"
                + " vendor_id = " + h.vendorId()), "vendor removed");
        assertEquals(0, count("SELECT COUNT(*) FROM parts WHERE part_id IN"
                + " (" + h.partStockId() + ", " + h.partNonStockId()
                + ")"), "parts removed");
        assertEquals(0, count("SELECT COUNT(*) FROM journal_entries WHERE"
                + " shop_id = " + h.shopId()), "journal removed");
        assertEquals(0, count("SELECT COUNT(*) FROM errs_audit_events WHERE"
                + " shop_id = " + h.shopId()), "audit removed");

        // The 2,332 real imported customers survive (existence, not
        // count: parallel lanes may drift the ambient pool).
        assertTrue(count("SELECT COUNT(*) FROM customers WHERE company_name"
                + " LIKE 'Frito%'") >= 1, "real imported customers intact");
    }

    @Test
    void closeIsIdempotent() {
        Env env = TestEnv.newEnv();
        long shopId = env.handles().shopId();
        env.close();
        env.close(); // no exception, no second wave of deletes
        try {
            assertEquals(0, count("SELECT COUNT(*) FROM shops WHERE"
                    + " shop_id = " + shopId), "shop gone once");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void foreignFixturesSurviveClose() throws Exception {
        String tag = "HYG-FOREIGN-" + System.nanoTime();
        long foreignShop;
        long foreignCust;
        try (Connection c = TestEnv.dataSource().getConnection()) {
            foreignShop = TestEnv.insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES (?, 'USD')", tag);
            foreignCust = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", tag);
        }
        Env env = TestEnv.newEnv();
        env.close();
        // A parallel lane's fixtures are never touched by this env's
        // close — cleanup deletes exactly what it planted.
        assertEquals(1, count("SELECT COUNT(*) FROM shops WHERE shop_id = "
                + foreignShop), "foreign shop survives");
        assertEquals(1, count("SELECT COUNT(*) FROM customers WHERE"
                + " customer_id = " + foreignCust),
                "foreign customer survives");
        // The same helpers the per-class planters use remove them.
        TestEnv.deleteShopFixtures(TestEnv.dataSource(), foreignShop);
        TestEnv.deleteCustomerFixtures(TestEnv.dataSource(), foreignCust);
        assertEquals(0, count("SELECT COUNT(*) FROM shops WHERE shop_id = "
                + foreignShop), "foreign shop removed by helper");
        assertEquals(0, count("SELECT COUNT(*) FROM customers WHERE"
                + " customer_id = " + foreignCust),
                "foreign customer removed by helper");
    }

    @Test
    void customerClosureRemovesChildrenAndRow() throws Exception {
        // ARME-style untracked planter: customer + contact + address +
        // alt, removed by one deleteCustomerFixtures call.
        long cust;
        try (Connection c = TestEnv.dataSource().getConnection()) {
            cust = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)",
                    "HYG-CUST-" + System.nanoTime());
            EngineDb.exec(c, "INSERT INTO customer_contacts (customer_id,"
                    + " name, phone, email, is_primary) VALUES (?, 'H', ?,"
                    + " 'h@contact.invalid', 1)", cust, "555-0100");
            EngineDb.exec(c, "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, address_line1, city, region,"
                    + " postal_code) VALUES (?, 'billing', '1 H Way',"
                    + " 'HVILLE', 'TS', '11111')", cust);
            EngineDb.exec(c, "INSERT INTO customer_alts (customer_id,"
                    + " company_name, phone_number) VALUES (?, ?, ?)",
                    cust, "HYG ALT", "555-0101");
        }
        TestEnv.deleteCustomerFixtures(TestEnv.dataSource(), cust);
        assertEquals(0, count("SELECT COUNT(*) FROM customer_contacts WHERE"
                + " customer_id = " + cust), "contact removed");
        assertEquals(0, count("SELECT COUNT(*) FROM customer_addresses WHERE"
                + " customer_id = " + cust), "address removed");
        assertEquals(0, count("SELECT COUNT(*) FROM customer_alts WHERE"
                + " customer_id = " + cust), "alt removed");
        assertEquals(0, count("SELECT COUNT(*) FROM customers WHERE"
                + " customer_id = " + cust), "customer removed");
    }
}
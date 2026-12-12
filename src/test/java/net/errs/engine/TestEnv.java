package net.errs.engine;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Test fixture factory for engine integration tests against the
 * DISPOSABLE MariaDB (docker errs-engine-db, port 33080). Never point at
 * a shared/production database: this class creates real rows.
 *
 * <p>Each {@link #newEngine()} call creates a fresh shop with its own
 * account map, stock location, customer, vendor and parts, keyed by a
 * random suffix — repeated runs never collide.
 */
public final class TestEnv {

    public static final String URL = System.getProperty("errs.test.url",
            "jdbc:mysql://127.0.0.1:33080/errs_db_2"
            + "?useSSL=false&allowPublicKeyRetrieval=true");
    public static final String USER = System.getProperty("errs.test.user",
            "errs");
    public static final String PASS = System.getProperty("errs.test.pass",
            "errs");

    /** Ids created for one test engine instance. */
    public record Handles(long shopId, long locationId, long customerId,
                          long vendorId, long partStockId,
                          long partNonStockId) {}

    /** Engine plus its fixture ids. */
    public record Env(ErrsEngine engine, Handles handles) {}

    private TestEnv() {}

    public static DriverManagerDataSource dataSource() {
        // No remote hosts or other database names, even via system properties.
        if (!URL.equals("jdbc:mysql://127.0.0.1:33080/errs_db_2?useSSL=false&allowPublicKeyRetrieval=true")) {
            throw new IllegalStateException("Tests require the disposable local errs_db_2 database");
        }
        DriverManagerDataSource source = new DriverManagerDataSource(URL, USER, PASS);
        try (Connection c = source.getConnection()) {
            if (!"errs_db_2".equals(c.getCatalog())) {
                throw new IllegalStateException("Unexpected test catalog");
            }
            var marker = EngineDb.querySingle(c,
                    "SELECT marker FROM errs_test_environment WHERE marker = 'DISPOSABLE'",
                    rs -> rs.getString(1));
            if (!"DISPOSABLE".equals(marker)) throw new IllegalStateException("Missing disposable marker");
        } catch (Exception e) {
            throw new IllegalStateException("Test database not verified; see DEPLOYMENT.md", e);
        }
        return source;
    }

    /**
     * Server-side current date. Fixtures and engine timestamps use DB
     * {@code NOW()}; deriving "today" from the DB (not the JVM clock)
     * keeps date-sensitive tests correct even when the DB container's
     * timezone differs from the host (e.g. UTC container vs EST host).
     */
    public static java.time.LocalDate dbToday() {
        try (Connection c = dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT CURDATE()");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getDate(1).toLocalDate();
            }
            throw new IllegalStateException("CURDATE() returned no row");
        } catch (Exception e) {
            throw new IllegalStateException("dbToday() failed", e);
        }
    }

    /**
     * Server-side current timestamp (matches {@code NOW()}-based fixtures
     * and engine timestamps regardless of JVM/server timezone skew).
     */
    public static java.time.LocalDateTime dbNow() {
        try (Connection c = dataSource().getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT NOW()");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getTimestamp(1).toLocalDateTime();
            }
            throw new IllegalStateException("NOW() returned no row");
        } catch (Exception e) {
            throw new IllegalStateException("dbNow() failed", e);
        }
    }

    public static Env newEnv() {
        return newEnv(NegativePolicy.ALLOW, TaxPolicy.ON_GROSS);
    }

    public static Env newEnv(NegativePolicy negPolicy, TaxPolicy taxPolicy) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        DriverManagerDataSource ds = dataSource();
        long shopId;
        try (Connection c = ds.getConnection()) {
            shopId = insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES (?, 'USD')", "TEST SHOP " + suffix);
            seedAccounts(c, shopId);
            EngineDb.exec(c,
                    "INSERT INTO stock_locations (shop_id, code, description)"
                    + " VALUES (?, ?, 'test main')", shopId, "MAIN-" + suffix);
            EngineDb.exec(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", "TEST CUST " + suffix);
            EngineDb.exec(c,
                    "INSERT INTO vendors (vendor_code, name) VALUES (?, ?)",
                    "VEND-" + suffix, "TEST VENDOR " + suffix);
            EngineDb.exec(c,
                    "INSERT INTO parts (part_number, description, stock_item,"
                    + " minimum_quantity, reorder_quantity)"
                    + " VALUES (?, 'stock test part', TRUE, 0, 0)",
                    "PSTOCK-" + suffix);
            EngineDb.exec(c,
                    "INSERT INTO parts (part_number, description, stock_item)"
                    + " VALUES (?, 'non-stock test part', FALSE)",
                    "PNSTOCK-" + suffix);
        } catch (Exception e) {
            throw new IllegalStateException("test env seed failed", e);
        }
        Handles handles = new Handles(
                shopId,
                queryLong(ds, "SELECT stock_location_id FROM stock_locations"
                        + " WHERE shop_id = ? AND code = ?",
                        shopId, "MAIN-" + suffix),
                queryLong(ds, "SELECT customer_id FROM customers"
                        + " WHERE company_name = ?", "TEST CUST " + suffix),
                queryLong(ds, "SELECT vendor_id FROM vendors"
                        + " WHERE vendor_code = ?", "VEND-" + suffix),
                queryLong(ds, "SELECT part_id FROM parts"
                        + " WHERE part_number = ?", "PSTOCK-" + suffix),
                queryLong(ds, "SELECT part_id FROM parts"
                        + " WHERE part_number = ?", "PNSTOCK-" + suffix));

        Map<String, String> slots = standardSlots();
        ErrsEngine.Config config = new ErrsEngine.Config(shopId, slots,
                handles.locationId(), negPolicy, taxPolicy);
        return new Env(new ErrsEngine(ds, config), handles);
    }

    /** Standard slot map used by test fixtures (copy + mutate for
     *  missing/inactive-slot tests). */
    public static Map<String, String> standardSlots() {
        Map<String, String> slots = new LinkedHashMap<>();
        slots.put(AccountMap.CHECKING, "1000");
        slots.put(AccountMap.ACCOUNTS_RECEIVABLE, "1040");
        slots.put(AccountMap.ACCOUNTS_PAYABLE, "1060");
        slots.put(AccountMap.INVENTORY_ASSET, "1200");
        slots.put(AccountMap.SALES_TAX, "2030");
        slots.put(AccountMap.WO_TOTAL, "3010");
        slots.put(AccountMap.LABOR_REVENUE, "3020");
        slots.put(AccountMap.PARTS_REVENUE, "3060");
        slots.put(AccountMap.PARTS_COG, "5010");
        slots.put(AccountMap.SUBLET_REVENUE, "3070");
        slots.put(AccountMap.SHOP_SUPPLIES, "3080");
        slots.put(AccountMap.DISCOUNTS, "3090");
        slots.put("apExpense", "5000");
        return slots;
    }

    private static void seedAccounts(Connection c, long shopId) {
        String[][] accounts = {
            {"1000", "CHECKING", "asset"},
            {"1040", "ACCOUNTS RECEIVABLE", "asset"},
            {"1060", "ACCOUNTS PAYABLE", "liability"},
            {"1200", "INVENTORY", "asset"},
            {"2030", "SALES TAX PAYABLE", "liability"},
            {"3010", "WORKORDERS", "revenue"},
            {"3020", "LABOR", "revenue"},
            {"3060", "PARTS", "revenue"},
            {"3070", "SUBLET", "revenue"},
            {"3080", "SHOP SUPPLIES", "revenue"},
            {"3090", "DISCOUNTS", "revenue"},
            {"5000", "SHOP EXPENSES", "expense"},
            {"5010", "COST OF GOODS SOLD", "expense"},
        };
        try {
            for (String[] a : accounts) {
                EngineDb.exec(c,
                        "INSERT INTO ledger_accounts (shop_id, account_code,"
                        + " name, account_type) VALUES (?, ?, ?, ?)",
                        shopId, a[0], a[1], a[2]);
            }
        } catch (Exception e) {
            throw new IllegalStateException("account seed failed", e);
        }
    }

    static long insertReturnKey(Connection c, String sql, Object... args)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql,
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
                throw new IllegalStateException("no generated key: " + sql);
            }
        }
    }

    static long queryLong(javax.sql.DataSource ds, String sql,
                          Object... args) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getLong(1);
                throw new IllegalStateException("no row: " + sql);
            }
        } catch (Exception e) {
            throw new IllegalStateException("query failed: " + sql, e);
        }
    }
}

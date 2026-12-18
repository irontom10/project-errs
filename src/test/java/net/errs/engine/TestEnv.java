package net.errs.engine;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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

    /** Engine plus its fixture ids. {@link #close()} deletes every row
     *  this env planted — the shop closure (children before parents,
     *  FK-safe) plus the tracked customer, vendor and parts — in one
     *  transaction. Idempotent: a second close deletes nothing.
     *  Consumers wire it via {@code @AfterEach} (or try-with-resources
     *  for local envs); {@link #closeAll} closes several at once. */
    public record Env(ErrsEngine engine, Handles handles)
            implements AutoCloseable {

        @Override
        public void close() {
            Handles h = handles();
            try (Connection c = dataSource().getConnection()) {
                c.setAutoCommit(false);
                deleteShopFixtures(c, h.shopId());
                deleteCustomerFixtures(c, h.customerId());
                deleteVendorFixtures(c, h.vendorId());
                deletePartFixtures(c, h.partStockId(), h.partNonStockId());
                c.commit();
            } catch (Exception e) {
                throw new IllegalStateException("env fixture cleanup"
                        + " failed for shop " + h.shopId(), e);
            }
        }
    }

    /** Close every env (nulls skipped; all are attempted before the
     *  first failure is rethrown so one broken env cannot strand the
     *  rest). Used by {@code @AfterEach}/{@code @AfterAll} wiring and
     *  by the fixture-hygiene contract test. */
    public static void closeAll(Env... envs) {
        closeAll(java.util.Arrays.asList(envs));
    }

    public static void closeAll(java.util.List<Env> envs) {
        RuntimeException first = null;
        for (Env e : envs) {
            if (e == null) continue;
            try {
                e.close();
            } catch (RuntimeException ex) {
                if (first == null) first = ex;
            }
        }
        if (first != null) throw first;
    }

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

    // ---- fixture cleanup (fx-fix-fixture-hygiene) -----------------------
    //
    // FK-safe deletion of exactly what a test planted. Order is derived
    // from information_schema.KEY_COLUMN_USAGE (children before parents);
    // every statement is idempotent, so cleanup is safe to re-run and
    // safe against a parallel lane's fixtures (scoped by the planted
    // shop/customer/vendor/part ids, never by broad name predicates).

    /** Delete one shop's full fixture closure (shop-scoped tables plus
     *  the global children hanging off them), children before parents. */
    public static void deleteShopFixtures(Connection c, long shopId)
            throws Exception {
        for (String sql : shopFixtureDeletes(shopId)) {
            EngineDb.exec(c, sql);
        }
    }

    public static void deleteShopFixtures(javax.sql.DataSource ds,
                                          long shopId) {
        withTx(ds, c -> deleteShopFixtures(c, shopId));
    }

    /** Delete customers: their shop-scoped dependents (WOs, invoices,
     *  estimates, payments, allocations, appointments, reminders and
     *  the engine journal entries sourced from them), their global
     *  children (addresses, contacts, alts, asset links) and the rows
     *  themselves. Shop closures that already removed the dependents
     *  are unaffected (idempotent). */
    public static void deleteCustomerFixtures(Connection c, long... ids)
            throws Exception {
        for (long id : ids) {
            for (String sql : customerFixtureDeletes(id)) {
                EngineDb.exec(c, sql);
            }
        }
    }

    public static void deleteCustomerFixtures(javax.sql.DataSource ds,
                                              long... ids) {
        withTx(ds, c -> deleteCustomerFixtures(c, ids));
    }

    /** Delete vendors: bills, bill lines, payments, allocations,
     *  purchase orders, vendor parts, sourced journal entries and the
     *  vendor rows. */
    public static void deleteVendorFixtures(Connection c, long... ids)
            throws Exception {
        for (long id : ids) {
            for (String sql : vendorFixtureDeletes(id)) {
                EngineDb.exec(c, sql);
            }
        }
    }

    public static void deleteVendorFixtures(javax.sql.DataSource ds,
                                            long... ids) {
        withTx(ds, c -> deleteVendorFixtures(c, ids));
    }

    /** Delete parts: kit components (both directions), aliases,
     *  prices, usage, canned-job lines, movements, vendor parts and
     *  the remaining line references, then the part rows. */
    public static void deletePartFixtures(Connection c, long... ids)
            throws Exception {
        for (long id : ids) {
            for (String sql : partFixtureDeletes(id)) {
                EngineDb.exec(c, sql);
            }
        }
    }

    public static void deletePartFixtures(javax.sql.DataSource ds,
                                          long... ids) {
        withTx(ds, c -> deletePartFixtures(c, ids));
    }

    private interface TxWork {
        void run(Connection c) throws Exception;
    }

    private static void withTx(javax.sql.DataSource ds, TxWork work) {
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            work.run(c);
            c.commit();
        } catch (Exception e) {
            throw new IllegalStateException("fixture cleanup failed", e);
        }
    }

    private static String woIn(long shopId) {
        return "SELECT work_order_id FROM work_orders WHERE shop_id ="
                + shopId;
    }

    private static List<String> shopFixtureDeletes(long s) {
        List<String> sql = new ArrayList<>();
        String wo = woIn(s);
        String wop = "SELECT work_order_part_id FROM work_order_parts"
                + " WHERE work_order_id IN (" + wo + ")";
        String wl = "SELECT work_order_labor_id FROM work_order_labor"
                + " WHERE work_order_id IN (" + wo + ")";
        String ws = "SELECT sublet_id FROM work_order_sublets"
                + " WHERE work_order_id IN (" + wo + ")";
        String inv = "SELECT invoice_id FROM invoices WHERE shop_id =" + s;
        String cp = "SELECT customer_payment_id FROM customer_payments"
                + " WHERE shop_id =" + s;
        String est = "SELECT estimate_id FROM estimates WHERE shop_id ="
                + s;
        String po = "SELECT purchase_order_id FROM purchase_orders"
                + " WHERE shop_id =" + s;
        String pol = "SELECT purchase_order_line_id FROM"
                + " purchase_order_lines WHERE purchase_order_id IN ("
                + po + ")";
        String vb = "SELECT vendor_bill_id FROM vendor_bills"
                + " WHERE shop_id =" + s;
        String vp = "SELECT vendor_payment_id FROM vendor_payments"
                + " WHERE shop_id =" + s;
        String users = "SELECT user_id FROM shop_users WHERE shop_id ="
                + s;
        String groups = "SELECT group_id FROM user_groups WHERE shop_id ="
                + s;
        String levels = "SELECT price_level_id FROM price_levels"
                + " WHERE shop_id =" + s;
        // children of work_orders (deepest first)
        sql.add("DELETE FROM time_entries WHERE work_order_id IN (" + wo
                + ") OR work_order_labor_id IN (" + wl + ")");
        sql.add("DELETE FROM inspection_results WHERE inspection_id IN"
                + " (SELECT inspection_id FROM inspections WHERE"
                + " work_order_id IN (" + wo + "))");
        sql.add("DELETE FROM inspections WHERE work_order_id IN (" + wo
                + ")");
        sql.add("DELETE FROM invoice_lines WHERE invoice_id IN (" + inv
                + ") OR source_work_order_part_id IN (" + wop
                + ") OR source_work_order_labor_id IN (" + wl
                + ") OR source_work_order_sublet_id IN (" + ws + ")");
        sql.add("DELETE FROM inventory_movements WHERE stock_location_id"
                + " IN (SELECT stock_location_id FROM stock_locations"
                + " WHERE shop_id =" + s + ") OR work_order_part_id IN ("
                + wop + ") OR purchase_order_line_id IN (" + pol + ")");
        sql.add("DELETE FROM work_order_parts WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_labor WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_sublets WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_charges WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_authorizations WHERE"
                + " work_order_id IN (" + wo + ")");
        // invoice/estimate/payment/PO/bill children
        sql.add("DELETE FROM estimate_lines WHERE estimate_id IN ("
                + est + ")");
        sql.add("DELETE FROM customer_payment_allocations WHERE"
                + " customer_payment_id IN (" + cp + ") OR invoice_id IN"
                + " (" + inv + ")");
        sql.add("DELETE FROM vendor_bill_lines WHERE vendor_bill_id IN ("
                + vb + ") OR purchase_order_line_id IN (" + pol + ")");
        sql.add("DELETE FROM purchase_order_lines WHERE purchase_order_id"
                + " IN (" + po + ")");
        sql.add("DELETE FROM vendor_payment_allocations WHERE"
                + " vendor_bill_id IN (" + vb + ") OR vendor_payment_id"
                + " IN (" + vp + ")");
        // shop-scoped parents (children first: invoices before WOs,
        // WOs before estimates — fk_wo_estimate)
        for (String t : new String[] {"customer_payments", "invoices",
                "work_orders", "estimates", "vendor_payments",
                "vendor_bills", "purchase_orders", "appointments",
                "maintenance_reminders", "maintenance_plans"}) {
            sql.add("DELETE FROM " + t + " WHERE shop_id = " + s);
        }
        // journal + accounts (self-FKs: every child of a fixture row
        // goes first — its own source/scope may fall outside the
        // predicate — then fixture children, then fixture parents)
        sql.add("DELETE FROM journal_lines WHERE journal_entry_id IN"
                + " (SELECT journal_entry_id FROM journal_entries WHERE"
                + " shop_id =" + s + " OR reverses_journal_entry_id IN"
                + " (SELECT journal_entry_id FROM journal_entries WHERE"
                + " shop_id =" + s + "))");
        sql.add("DELETE FROM journal_entries WHERE"
                + " reverses_journal_entry_id IN (SELECT journal_entry_id"
                + " FROM journal_entries WHERE shop_id =" + s + ")");
        sql.add("DELETE FROM journal_entries WHERE shop_id = " + s
                + " AND reverses_journal_entry_id IS NOT NULL");
        sql.add("DELETE FROM journal_entries WHERE shop_id = " + s);
        sql.add("DELETE FROM ledger_accounts WHERE parent_account_id IN"
                + " (SELECT ledger_account_id FROM ledger_accounts WHERE"
                + " shop_id =" + s + ")");
        sql.add("DELETE FROM ledger_accounts WHERE shop_id = " + s
                + " AND parent_account_id IS NOT NULL");
        sql.add("DELETE FROM ledger_accounts WHERE shop_id = " + s);
        // users, groups, audit
        sql.add("DELETE FROM errs_audit_events WHERE shop_id = " + s);
        sql.add("DELETE FROM audit_events WHERE actor_user_id IN ("
                + users + ")");
        sql.add("DELETE FROM shop_user_permissions WHERE user_id IN ("
                + users + ")");
        sql.add("DELETE FROM user_group_permissions WHERE group_id IN ("
                + groups + ")");
        sql.add("DELETE FROM user_group_members WHERE group_id IN ("
                + groups + ") OR user_id IN (" + users + ")");
        sql.add("DELETE FROM user_groups WHERE shop_id = " + s);
        sql.add("DELETE FROM shop_users WHERE shop_id = " + s);
        // pricing references, then levels
        sql.add("DELETE FROM part_usage WHERE shop_id = " + s);
        sql.add("DELETE FROM labor_prices WHERE price_level_id IN ("
                + levels + ")");
        sql.add("DELETE FROM part_prices WHERE price_level_id IN ("
                + levels + ")");
        sql.add("DELETE FROM price_levels WHERE shop_id = " + s);
        // shop-scoped tables without inbound FKs
        for (String t : new String[] {"attachments", "shop_preferences",
                "starting_numbers", "screen_sorts", "export_marks",
                "internal_reminders", "customer_contract_prices",
                "customer_pricing", "pricing_decisions", "pricing_levels",
                "pricing_matrix_tiers", "labor_track_types",
                "part_groups", "pay_types", "bank_accounts",
                "bank_account_types", "check_payees", "check_stub_lines",
                "check_transactions", "check_writer_prefs",
                "cash_drawer_days", "deposit_links", "zip_codes",
                "vehicle_makes", "vehicle_models", "vehicle_engines",
                "vehicle_transmissions"}) {
            sql.add("DELETE FROM " + t + " WHERE shop_id = " + s);
        }
        sql.add("DELETE FROM stock_locations WHERE shop_id = " + s);
        sql.add("DELETE FROM shops WHERE shop_id = " + s);
        return sql;
    }

    private static List<String> customerFixtureDeletes(long cu) {
        List<String> sql = new ArrayList<>();
        String wo = "SELECT work_order_id FROM work_orders WHERE"
                + " customer_id = " + cu;
        String jeWhere = "source_reference IN (SELECT work_order_number"
                + " FROM work_orders WHERE customer_id = " + cu + ") OR"
                + " source_reference IN (SELECT CONCAT('PAYMENT-', reference)"
                + " FROM customer_payments WHERE customer_id = " + cu
                + ")";
        sql.add("DELETE FROM journal_lines WHERE journal_entry_id IN"
                + " (SELECT journal_entry_id FROM journal_entries WHERE"
                + " " + jeWhere + " OR reverses_journal_entry_id IN"
                + " (SELECT journal_entry_id FROM journal_entries WHERE"
                + " " + jeWhere + "))");
        // fk_journal_reverses: drop every entry that reverses a
        // fixture entry (its own source may fall outside the
        // predicate), then fixture reversals, then the fixture
        // originals.
        sql.add("DELETE FROM journal_entries WHERE"
                + " reverses_journal_entry_id IN (SELECT journal_entry_id"
                + " FROM journal_entries WHERE " + jeWhere + ")");
        sql.add("DELETE FROM journal_entries WHERE (" + jeWhere
                + ") AND reverses_journal_entry_id IS NOT NULL");
        sql.add("DELETE FROM journal_entries WHERE " + jeWhere);
        sql.add("DELETE FROM customer_payment_allocations WHERE"
                + " customer_id = " + cu + " OR invoice_id IN (SELECT"
                + " invoice_id FROM invoices WHERE customer_id = " + cu
                + ") OR customer_payment_id IN (SELECT"
                + " customer_payment_id FROM customer_payments WHERE"
                + " customer_id = " + cu + ")");
        sql.add("DELETE FROM customer_payments WHERE customer_id = "
                + cu);
        sql.add("DELETE FROM invoice_lines WHERE invoice_id IN (SELECT"
                + " invoice_id FROM invoices WHERE customer_id = " + cu
                + ") OR source_work_order_part_id IN (SELECT"
                + " work_order_part_id FROM work_order_parts WHERE"
                + " work_order_id IN (" + wo + ")) OR"
                + " source_work_order_labor_id IN (SELECT"
                + " work_order_labor_id FROM work_order_labor WHERE"
                + " work_order_id IN (" + wo + ")) OR"
                + " source_work_order_sublet_id IN (SELECT"
                + " sublet_id FROM work_order_sublets WHERE"
                + " work_order_id IN (" + wo + "))");
        sql.add("DELETE FROM invoices WHERE customer_id = " + cu);
        sql.add("DELETE FROM time_entries WHERE work_order_id IN (" + wo
                + ") OR work_order_labor_id IN (SELECT"
                + " work_order_labor_id FROM work_order_labor WHERE"
                + " work_order_id IN (" + wo + "))");
        sql.add("DELETE FROM inspection_results WHERE inspection_id IN"
                + " (SELECT inspection_id FROM inspections WHERE"
                + " work_order_id IN (" + wo + "))");
        sql.add("DELETE FROM inspections WHERE work_order_id IN (" + wo
                + ")");
        sql.add("DELETE FROM inventory_movements WHERE work_order_part_id"
                + " IN (SELECT work_order_part_id FROM work_order_parts"
                + " WHERE work_order_id IN (" + wo + "))");
        sql.add("DELETE FROM work_order_parts WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_labor WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_sublets WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_charges WHERE work_order_id IN ("
                + wo + ")");
        sql.add("DELETE FROM work_order_authorizations WHERE"
                + " work_order_id IN (" + wo + ")");
        sql.add("DELETE FROM work_orders WHERE customer_id = " + cu);
        sql.add("DELETE FROM estimate_lines WHERE estimate_id IN (SELECT"
                + " estimate_id FROM estimates WHERE customer_id = "
                + cu + ")");
        sql.add("DELETE FROM estimates WHERE customer_id = " + cu);
        sql.add("DELETE FROM appointments WHERE customer_id = " + cu);
        sql.add("DELETE FROM maintenance_reminders WHERE customer_id = "
                + cu);
        sql.add("DELETE FROM customer_addresses WHERE customer_id = "
                + cu);
        sql.add("DELETE FROM customer_contacts WHERE customer_id = "
                + cu);
        sql.add("DELETE FROM customer_alts WHERE customer_id = " + cu);
        sql.add("DELETE FROM asset_customer_links WHERE customer_id = "
                + cu);
        sql.add("DELETE FROM customers WHERE customer_id = " + cu);
        return sql;
    }

    private static List<String> vendorFixtureDeletes(long v) {
        List<String> sql = new ArrayList<>();
        String vb = "SELECT vendor_bill_id FROM vendor_bills WHERE"
                + " vendor_id = " + v;
        String vp = "SELECT vendor_payment_id FROM vendor_payments WHERE"
                + " vendor_id = " + v;
        String po = "SELECT purchase_order_id FROM purchase_orders WHERE"
                + " vendor_id = " + v;
        String jeWhere = "source_reference IN (SELECT CONCAT('BILL-', vendor_bill_id)"
                + " FROM vendor_bills WHERE vendor_id = " + v + ") OR"
                + " source_reference IN (SELECT CONCAT('VENDOR-PAYMENT-', reference)"
                + " FROM vendor_payments WHERE vendor_id = " + v + ")";
        sql.add("DELETE FROM journal_lines WHERE journal_entry_id IN"
                + " (SELECT journal_entry_id FROM journal_entries WHERE"
                + " " + jeWhere + " OR reverses_journal_entry_id IN"
                + " (SELECT journal_entry_id FROM journal_entries WHERE"
                + " " + jeWhere + "))");
        sql.add("DELETE FROM journal_entries WHERE"
                + " reverses_journal_entry_id IN (SELECT journal_entry_id"
                + " FROM journal_entries WHERE " + jeWhere + ")");
        sql.add("DELETE FROM journal_entries WHERE (" + jeWhere
                + ") AND reverses_journal_entry_id IS NOT NULL");
        sql.add("DELETE FROM journal_entries WHERE " + jeWhere);
        sql.add("DELETE FROM vendor_payment_allocations WHERE vendor_id ="
                + " " + v + " OR vendor_bill_id IN (" + vb + ") OR"
                + " vendor_payment_id IN (" + vp + ")");
        sql.add("DELETE FROM vendor_bill_lines WHERE vendor_bill_id IN ("
                + vb + ") OR purchase_order_line_id IN (SELECT"
                + " purchase_order_line_id FROM purchase_order_lines"
                + " WHERE purchase_order_id IN (" + po + "))");
        sql.add("DELETE FROM vendor_payments WHERE vendor_id = " + v);
        sql.add("DELETE FROM vendor_bills WHERE vendor_id = " + v);
        sql.add("DELETE FROM purchase_order_lines WHERE purchase_order_id"
                + " IN (" + po + ")");
        sql.add("DELETE FROM purchase_orders WHERE vendor_id = " + v);
        sql.add("DELETE FROM vendor_parts WHERE vendor_id = " + v
                + " OR part_id IN (SELECT part_id FROM parts WHERE"
                + " vendor_id = " + v + ")");
        sql.add("DELETE FROM work_order_parts WHERE vendor_id = " + v);
        sql.add("DELETE FROM work_order_sublets WHERE vendor_id = " + v);
        sql.add("DELETE FROM vendors WHERE vendor_id = " + v);
        return sql;
    }

    private static List<String> partFixtureDeletes(long p) {
        List<String> sql = new ArrayList<>();
        sql.add("DELETE FROM part_kit_components WHERE kit_part_id = "
                + p);
        sql.add("DELETE FROM part_kit_components WHERE component_part_id"
                + " = " + p);
        sql.add("DELETE FROM part_aliases WHERE part_id = " + p);
        sql.add("DELETE FROM part_prices WHERE part_id = " + p);
        sql.add("DELETE FROM part_usage WHERE part_id = " + p);
        sql.add("DELETE FROM canned_job_lines WHERE part_id = " + p);
        sql.add("DELETE FROM inventory_movements WHERE part_id = " + p);
        sql.add("DELETE FROM vendor_parts WHERE part_id = " + p);
        sql.add("DELETE FROM work_order_parts WHERE part_id = " + p);
        sql.add("DELETE FROM estimate_lines WHERE part_id = " + p);
        sql.add("DELETE FROM purchase_order_lines WHERE part_id = " + p);
        sql.add("DELETE FROM vendor_bill_lines WHERE part_id = " + p);
        sql.add("DELETE FROM parts WHERE part_id = " + p);
        return sql;
    }
}

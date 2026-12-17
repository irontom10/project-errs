package net.errs.portable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import net.errs.engine.EngineDb;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Startup migration runner: fresh H2 (experiment-shaped) shops converge
 *  to the full numbered-migration schema; reruns are idempotent; already
 *  applied effects (H2 baseline, hand-applied MySQL) are recorded, not
 *  re-run. Mirrors the errs_db_2 compatibility requirement: the ledger
 *  entries '0012_company_preferences' and '0013_pricing' are reused. */
class MigrationRunnerTest {

    private Connection freshShop() throws Exception {
        Connection c = DriverManager.getConnection(
                PortableStore.experimentUrl(), "sa", "");
        PortableStore.initialize(c);
        return c;
    }

    private static List<String> versions(Connection c) throws Exception {
        return net.errs.engine.EngineDb.queryList(c,
                "SELECT version FROM schema_migrations ORDER BY version",
                rs -> rs.getString(1));
    }

    private static boolean table(Connection c, String name) throws Exception {
        try (var s = c.createStatement();
             var r = s.executeQuery("SELECT COUNT(*) FROM " + name)) {
            return r.next();
        } catch (java.sql.SQLException e) {
            assertEquals("42S02", e.getSQLState(), "unexpected error for " + name);
            return false;
        }
    }

    @Test
    void freshShopGainsPricingAndPreferences() throws Exception {
        try (Connection c = freshShop()) {
            // Reproduce the reported gap: no runner meant no pricing
            // tables, so PricingService.installed() was false and the
            // forms showed "Apply pricing migration 013".
            assertFalse(table(c, "pricing_levels"));
            assertFalse(table(c, "shop_preferences"));
            MigrationRunner.run(c, 1);
            assertTrue(table(c, "pricing_levels"));
            assertTrue(table(c, "pricing_matrix_tiers"));
            assertTrue(table(c, "customer_pricing"));
            assertTrue(table(c, "customer_contract_prices"));
            assertTrue(table(c, "pricing_decisions"));
            assertTrue(table(c, "shop_preferences"));
            var v = versions(c);
            assertTrue(v.contains("0012_company_preferences"));
            assertTrue(v.contains("0013_pricing"));
        }
    }

    @Test
    void baselineBakedMigrationsAreRecordedNotRerun() throws Exception {
        try (Connection c = freshShop()) {
            // portable-v1 bakes 003-010 and portable-auth applies 011;
            // the runner must record those versions without executing.
            assertTrue(table(c, "labor_track_types"));
            assertTrue(table(c, "zip_codes"));
            MigrationRunner.run(c, 1);
            var v = versions(c);
            assertTrue(v.containsAll(List.of("0003_reminders",
                    "0004_customer_comments", "0005_zip_codes",
                    "0006_customer_source_type", "0007_vehicle_catalog",
                    "0008_part_groups", "0009_part_usage",
                    "0010_labor_tracks", "0011_auth_hardening",
                    "0012_company_preferences", "0013_pricing")));
            // One ledger row per version (no duplicate inserts).
            assertEquals(v.size(),
                    versions(c).stream().distinct().count());
        }
    }

    /** 0017: the import's work_orders legacy Status/Type columns.
     *  The H2 baseline already carries them (portable-v1), so the
     *  runner must record the version without re-running the ALTER;
     *  errs_db_2 (legacy raw schema) gains the columns for real. */
    @Test
    void workOrderLegacyColumnsConverge() throws Exception {
        try (Connection c = freshShop()) {
            MigrationRunner.run(c, 1);
            assertTrue(versions(c).contains(
                    "0017_work_order_legacy_columns"),
                    "0017 must be recorded on the H2 baseline");
            try (var s = c.createStatement();
                 var r = s.executeQuery("SELECT legacy_status,"
                         + " legacy_type FROM work_orders LIMIT 1")) {
                // The query parses: both columns exist. The fresh shop
                // has no work orders, so no row follows.
                assertFalse(r.next());
            }
        }
    }

    /** 0018: mdb_source.original widened to LONGBLOB (MySQL BLOB caps
     *  at 65,535 bytes — the real 188 MB legacy MDB truncated on
     *  insert). The empty marker table is the effect probe; it must
     *  exist and stay empty so emptyShop() and the wipe ignore it. */
    @Test
    void wideMdbSourceConverges() throws Exception {
        try (Connection c = freshShop()) {
            MigrationRunner.run(c, 1);
            assertTrue(versions(c).contains("0018_wide_mdb_source"),
                    "0018 must be recorded");
            try (var s = c.createStatement();
                 var r = s.executeQuery(
                         "SELECT COUNT(*) FROM _mig_0018_wide_source")) {
                assertTrue(r.next());
                assertEquals(0, r.getInt(1),
                        "the marker stays empty (emptyShop contract)");
            }
        }
    }

    @Test
    void rerunIsIdempotent() throws Exception {
        try (Connection c = freshShop()) {
            MigrationRunner.run(c, 1);
            var before = versions(c);
            MigrationRunner.run(c, 1);
            assertEquals(before, versions(c));
            assertTrue(table(c, "pricing_levels"));
        }
    }

    @Test
    void handAppliedEffectIsRecordedWithoutRerun() throws Exception {
        try (Connection c = freshShop()) {
            // Simulate the integrator's manual errs_db_2 state: the
            // pricing tables exist but the ledger has not recorded them
            // (the fresh baseline knows only its own versions).
            try (var s = c.createStatement()) {
                s.execute("CREATE TABLE pricing_levels (shop_id BIGINT NOT NULL,"
                        + " level_code CHAR(1) NOT NULL, PRIMARY KEY (shop_id, level_code))");
            }
            MigrationRunner.run(c, 1);
            var v = versions(c);
            assertTrue(v.contains("0013_pricing"));
            assertTrue(v.contains("0012_company_preferences"));
            // The pre-existing hand-created table is untouched.
            assertTrue(table(c, "pricing_levels"));
        }
    }

    @Test
    void independentFreshDatabasesConvergeSeparately() throws Exception {
        try (Connection a = freshShop(); Connection b = freshShop()) {
            MigrationRunner.run(a, 1);
            MigrationRunner.run(b, 1);
            assertTrue(table(a, "pricing_levels"));
            assertTrue(table(b, "pricing_levels"));
        }
    }

    /** 0020: the system/interchange lane (QB+Peachtree export marks,
     *  attachments, security groups, screen sorts, starting numbers).
     *  Fresh H2 shops gain every table; a rerun is a no-op. */
    @Test
    void systemInterchangeTablesConverge() throws Exception {
        try (Connection c = freshShop()) {
            for (String t : List.of("export_marks", "attachments",
                    "user_groups", "user_group_members",
                    "user_group_permissions", "screen_sorts",
                    "starting_numbers")) {
                assertFalse(table(c, t), t + " must not pre-exist");
            }
            MigrationRunner.run(c, 1);
            for (String t : List.of("export_marks", "attachments",
                    "user_groups", "user_group_members",
                    "user_group_permissions", "screen_sorts",
                    "starting_numbers")) {
                assertTrue(table(c, t), t + " must exist after 0020");
            }
            assertTrue(versions(c).contains("0020_system_interchange"));
            // Effect probes parse and succeed on the empty tables.
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT mark_id FROM export_marks LIMIT 1", rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT attachment_id FROM attachments LIMIT 1", rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT group_id FROM user_groups LIMIT 1", rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT sort_id FROM screen_sorts LIMIT 1", rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT shop_id FROM starting_numbers LIMIT 1", rs -> 1));
        }
    }

    /** 0022 (banking lane, round-8 wave C): the bank/check/cash/pay-
     *  type tables converge on a fresh database and their effect
     *  probes parse and succeed on the empty tables (the legacy
     *  population carried zero-to-few rows — probes must not assume
     *  rows). */
    @Test
    void bankingTablesConverge() throws Exception {
        try (Connection c = freshShop()) {
            for (String t : List.of("bank_accounts", "bank_account_types",
                    "check_transactions", "check_stub_lines",
                    "check_payees", "check_writer_prefs",
                    "cash_drawer_days", "deposit_links", "pay_types")) {
                assertFalse(table(c, t), t + " must not pre-exist");
            }
            MigrationRunner.run(c, 1);
            for (String t : List.of("bank_accounts", "bank_account_types",
                    "check_transactions", "check_stub_lines",
                    "check_payees", "check_writer_prefs",
                    "cash_drawer_days", "deposit_links", "pay_types")) {
                assertTrue(table(c, t), t + " must exist after 0022");
            }
            assertTrue(versions(c).contains("0022_banking"));
            // Effect probes parse and succeed on the empty tables.
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT bank_account_id FROM bank_accounts LIMIT 1",
                    rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT trans_id FROM check_transactions LIMIT 1",
                    rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT drawer_id FROM cash_drawer_days LIMIT 1",
                    rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pay_type_id FROM pay_types LIMIT 1", rs -> 1));
        }
    }

    /** 0022 hand-applied convergence: hand-created banking tables
     *  (no ledger row) record the version without re-running DDL. */
    @Test
    void bankingHandAppliedIsRecordedWithoutRerun() throws Exception {
        try (Connection c = freshShop()) {
            try (var s = c.createStatement()) {
                s.execute("CREATE TABLE bank_accounts (bank_account_id"
                        + " BIGINT NOT NULL, shop_id BIGINT NOT NULL,"
                        + " account_number VARCHAR(50) NOT NULL)");
            }
            MigrationRunner.run(c, 1);
            assertTrue(versions(c).contains("0022_banking"));
        }
    }

    /** 0023 (round-8 wave G): commission flags on the WO line tables
     *  (frmCOMPartsLabor — lcomp/lcomp_date, pcomp/pcomp_date,
     *  parts employee_id) + customer_alts (frmCustomerAltSub). The H2
     *  baseline bakes the columns and the table (portable-v1 mirror),
     *  so the runner records the version without re-running; the
     *  errs_db_2 ALTER path is proven by
     *  H2GridSqlCompatTest.commissionAltMigrationSqlExecutesOnH2
     *  against a pre-0023 shape. Effect probes parse and succeed on
     *  the empty tables (never a row-count over an empty table). */
    @Test
    void commissionAltConverges() throws Exception {
        try (Connection c = freshShop()) {
            // Baseline-baked effects parse before the runner (0017
            // shape): the fresh shop already carries the columns.
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT lcomp, lcomp_date FROM work_order_labor"
                    + " LIMIT 1", rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pcomp, pcomp_date, employee_id"
                    + " FROM work_order_parts LIMIT 1", rs -> 1));
            MigrationRunner.run(c, 1);
            assertTrue(table(c, "customer_alts"));
            assertTrue(versions(c).contains("0023_commission_alt"));
            // Effect probes parse and succeed on the empty tables.
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT lcomp FROM work_order_labor LIMIT 1", rs -> 1));
            assertDoesNotThrow(() -> net.errs.engine.EngineDb.querySingle(c,
                    "SELECT alt_id FROM customer_alts LIMIT 1", rs -> 1));
            // customer_alts carries the customer contact shape: a row
            // lands with the legacy column widths and the FK holds.
            EngineDb.exec(c, "INSERT INTO customers (customer_id)"
                    + " VALUES (902301)");
            EngineDb.exec(c, "INSERT INTO customer_alts (customer_id,"
                    + " company_name, contact_first_name,"
                    + " contact_last_name, phone_number) VALUES"
                    + " (902301, 'Alt Co', 'Alt', 'Person',"
                    + " '555-019-2837')");
            assertEquals("Alt Co", EngineDb.querySingle(c,
                    "SELECT company_name FROM customer_alts"
                    + " WHERE customer_id = 902301",
                    rs -> rs.getString(1)));
            EngineDb.exec(c, "DELETE FROM customer_alts"
                    + " WHERE customer_id = 902301");
            EngineDb.exec(c, "DELETE FROM customers"
                    + " WHERE customer_id = 902301");
        }
    }

    /** 0020 hand-applied convergence: a database where the tables were
     *  created by hand (no ledger row) records the version without
     *  re-running the DDL. */
    @Test
    void systemInterchangeHandAppliedIsRecordedWithoutRerun()
            throws Exception {
        try (Connection c = freshShop()) {
            try (var s = c.createStatement()) {
                s.execute("CREATE TABLE export_marks (mark_id BIGINT"
                        + " NOT NULL, shop_id BIGINT NOT NULL,"
                        + " work_order_id BIGINT NOT NULL,"
                        + " system_code VARCHAR(10) NOT NULL,"
                        + " exported_at DATETIME(6) NOT NULL,"
                        + " exported_by BIGINT, undone_at DATETIME(6),"
                        + " undone_by BIGINT)");
            }
            MigrationRunner.run(c, 1);
            assertTrue(versions(c).contains("0020_system_interchange"));
        }
    }

    /** 0021: errs_audit_events.action widened VARCHAR(16) -> VARCHAR(32)
      *  so the group vocabulary fits (GROUP_PERMISSIONS = 17,
      *  GROUP_MEMBER_REMOVE = 19). The empty marker table is the effect
      *  probe (same pattern as 0018); the insert below is the effect
      *  itself — a 19-char action fails on the old width. */
    @Test
    void auditActionWidenConverges() throws Exception {
        try (Connection c = freshShop()) {
            MigrationRunner.run(c, 1);
            assertTrue(versions(c).contains("0021_audit_action_widen"),
                    "0021 must be recorded");
            try (var s = c.createStatement();
                 var r = s.executeQuery(
                         "SELECT COUNT(*) FROM _mig_0021_audit_wide")) {
                assertTrue(r.next());
                assertEquals(0, r.getInt(1),
                        "the marker stays empty (emptyShop contract)");
            }
            EngineDb.exec(c, "INSERT INTO errs_audit_events"
                    + " (shop_id, actor_user_id, action, target)"
                    + " VALUES (1, 1, 'GROUP_MEMBER_REMOVE', 'group/1')");
            assertEquals("GROUP_MEMBER_REMOVE", EngineDb.querySingle(c,
                    "SELECT action FROM errs_audit_events"
                    + " WHERE action = 'GROUP_MEMBER_REMOVE'",
                    rs -> rs.getString(1)));
        }
    }

    @Test
    void zipSeedLoadsTheUsDatasetOnce() throws Exception {
        try (Connection c = freshShop()) {
            MigrationRunner.run(c, 1);
            long count = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM zip_codes WHERE shop_id = 1",
                    rs -> rs.getLong(1));
            assertTrue(count > 40000, "seed row count " + count);
            assertTrue(versions(c).contains(MigrationRunner.ZIP_SEED_VERSION));
            // Known rows: civilian and military (empty state) entries.
            var beverly = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT city, state, state_name FROM zip_codes"
                    + " WHERE shop_id = 1 AND zip_code = '90210'",
                    rs -> rs.getString(1) + "/" + rs.getString(2));
            assertEquals("Beverly Hills/CA", beverly);
            var apo = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT city FROM zip_codes"
                    + " WHERE shop_id = 1 AND zip_code = '09001'",
                    rs -> rs.getString(1));
            assertEquals("APO AA", apo);
            // Idempotent: a rerun neither duplicates nor re-seeds.
            MigrationRunner.run(c, 1);
            long after = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM zip_codes WHERE shop_id = 1",
                    rs -> rs.getLong(1));
            assertEquals(count, after);
        }
    }

    @Test
    void zipSeedKeepsExistingShopRows() throws Exception {
        try (Connection c = freshShop()) {
            // 00501 exists in the dataset as Holtsville; a legacy/shop
            // row must win (INSERT IGNORE on the unique shop+zip key).
            net.errs.engine.EngineDb.exec(c,
                    "INSERT INTO zip_codes (shop_id, zip_code, city, state,"
                    + " state_name) VALUES (1, '00501', 'Legacy Zip', 'NY',"
                    + " 'New York')");
            MigrationRunner.run(c, 1);
            String city = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT city FROM zip_codes WHERE shop_id = 1"
                    + " AND zip_code = '00501'",
                    rs -> rs.getString(1));
            assertEquals("Legacy Zip", city);
        }
    }
}

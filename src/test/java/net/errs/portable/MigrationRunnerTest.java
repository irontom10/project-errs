package net.errs.portable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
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
}

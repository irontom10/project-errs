package net.errs.portable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import net.errs.engine.EngineDb;
import org.h2.tools.RunScript;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Startup migration runner for the numbered additive migrations
 * (db/*-migration-003..018.sql). PortableStore bakes the ERRS DB 2.0
 * baseline (through app migration 010) and portable-auth (011) into the
 * H2 baseline script; MySQL deployments applied the same files by hand
 * (DEPLOYMENT.md) and the ledger only recorded 0001/0002. This runner
 * converges every database: each pending migration is applied in version
 * order and recorded in schema_migrations, exactly once.
 *
 * <p>Idempotence does not rely on the SQL alone: a migration whose effect
 * is already present (table or column probe succeeds) is recorded without
 * re-running, so hand-applied databases (errs_db_2) and the H2 baseline
 * (which contains 003-010 inline) converge cleanly. Files that are NOT
 * safely additive stay manual and are documented in FIXES-MISC.md:
 * hist-ledger-repair-014.sql (data repair for the HIST ledger import)
 * and the auth-migration-001/002 pair (pre-numbering baseline).</p>
 *
 * <p>Version names '0012_company_preferences' and '0013_pricing' reuse
 * the ledger entries the integrator recorded when those migrations were
 * applied by hand to errs_db_2.</p>
 *
 * <p>After the schema migrations, the vendored US ZIP dataset
 * (db/seed/us-zips.csv, GeoNames CC BY 4.0) is loaded once per database
 * for the served shop (ledger 0015_us_zip_seed): INSERT IGNORE keeps
 * legacy/shop zip rows on conflict. Offline-first autocomplete data;
 * no network access at startup.</p>
 */
@Component
public class MigrationRunner implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(MigrationRunner.class);

    /** Vendored US ZIP seed (GeoNames CC BY 4.0) loaded once per shop. */
    static final String ZIP_SEED_VERSION = "0015_us_zip_seed";
    static final String ZIP_SEED_RESOURCE = "/db/seed/us-zips.csv";

    /** One numbered migration: ledger version, SQL resource and a probe
     *  that succeeds exactly when the migration's effect is present. */
    record Migration(String version, String resource, String probe) {}

    static final java.util.List<Migration> MIGRATIONS = java.util.List.of(
            new Migration("0003_reminders", "/db/reminders-migration-003.sql",
                    "SELECT shop_id FROM maintenance_plans LIMIT 1"),
            new Migration("0004_customer_comments", "/db/customer-comments-migration-004.sql",
                    "SELECT internal_comments FROM customers LIMIT 1"),
            new Migration("0005_zip_codes", "/db/zip-codes-migration-005.sql",
                    "SELECT zip_code FROM zip_codes LIMIT 1"),
            new Migration("0006_customer_source_type", "/db/customer-source-type-migration-006.sql",
                    "SELECT customer_type FROM customers LIMIT 1"),
            new Migration("0007_vehicle_catalog", "/db/vehicle-catalog-migration-007.sql",
                    "SELECT make_id FROM vehicle_makes LIMIT 1"),
            new Migration("0008_part_groups", "/db/part-group-migration-008.sql",
                    "SELECT group_id FROM part_groups LIMIT 1"),
            new Migration("0009_part_usage", "/db/part-usage-migration-009.sql",
                    "SELECT usage_id FROM part_usage LIMIT 1"),
            new Migration("0010_labor_tracks", "/db/labor-track-migration-010.sql",
                    "SELECT track_id FROM labor_track_types LIMIT 1"),
            new Migration("0011_auth_hardening", "/db/auth-migration-011.sql",
                    "SELECT is_owner FROM shop_users LIMIT 1"),
            new Migration("0012_company_preferences", "/db/company-preferences-migration-012.sql",
                    "SELECT pref_key FROM shop_preferences LIMIT 1"),
            new Migration("0013_pricing", "/db/pricing-migration-013.sql",
                    "SELECT level_code FROM pricing_levels LIMIT 1"),
            new Migration("0016_import_support",
                    "/db/import-support-migration-016.sql",
                    "SELECT sha256 FROM mdb_source LIMIT 1"),
            new Migration("0017_work_order_legacy_columns",
                    "/db/work-order-legacy-migration-017.sql",
                    "SELECT legacy_status FROM work_orders LIMIT 1"),
            new Migration("0018_wide_mdb_source",
                    "/db/wide-mdb-source-migration-018.sql",
                    "SELECT id FROM _mig_0018_wide_source LIMIT 1"),
            new Migration("0019_standard_recommendations",
                    "/db/standard-recommendations-migration-019.sql",
                    "SELECT rec_title FROM standard_recommendations"
                    + " LIMIT 1"),
            new Migration("0020_system_interchange",
                    "/db/system-interchange-migration-0020.sql",
                    "SELECT mark_id FROM export_marks LIMIT 1"),
            new Migration("0021_audit_action_widen",
                    "/db/audit-action-widen-migration-0021.sql",
                    "SELECT id FROM _mig_0021_audit_wide LIMIT 1"),
            new Migration("0022_banking",
                    "/db/banking-migration-0022.sql",
                    "SELECT bank_account_id FROM bank_accounts LIMIT 1"),
            new Migration("0023_commission_alt",
                    "/db/commission-alt-migration-0023.sql",
                    "SELECT lcomp FROM work_order_labor LIMIT 1"),
            new Migration("0024_employee_parity",
                    "/db/employee-parity-migration-0024.sql",
                    "SELECT supervisor FROM employees LIMIT 1"),
            new Migration("0025_vehicle_axle_aircond",
                    "/db/vehicle-axle-aircond-migration-0025.sql",
                    "SELECT drive_axel FROM assets LIMIT 1"));

    private final javax.sql.DataSource dataSource;
    private final long shopId;

    public MigrationRunner(javax.sql.DataSource dataSource,
                           @Value("${errs.shop-id:1}") long shopId) {
        this.dataSource = dataSource;
        this.shopId = shopId;
    }

    @Override
    public void afterPropertiesSet() throws Exception {
        // Runs during context refresh, before the web server accepts
        // requests; every profile (portable/dev/server/app) converges.
        try (Connection c = dataSource.getConnection()) {
            run(c, shopId);
        }
    }

    /** Apply pending numbered migrations to one connection. Callable
     *  outside Spring (tests, offline import) with an explicit shop id. */
    public static void run(Connection c, long shopId)
            throws SQLException, IOException {
        for (Migration m : MIGRATIONS) {
            if (recorded(c, m.version())) continue;
            if (present(c, m.probe())) {
                // Hand-applied (errs_db_2) or baked into the H2 baseline
                // (portable-v1 contains 003-010): record, do not re-run.
                record(c, m.version());
                log.info("migration {} already present; recorded", m.version());
                continue;
            }
            try (var sql = new InputStreamReader(
                    MigrationRunner.class.getResourceAsStream(m.resource()),
                    StandardCharsets.UTF_8)) {
                RunScript.execute(c, sql);
            }
            record(c, m.version());
            log.info("migration {} applied", m.version());
        }
        seedZips(c, shopId);
    }

    /** Load the vendored US ZIP dataset for one shop, once per database.
     *  INSERT IGNORE (H2 MySQL mode + MariaDB) keeps rows that already
     *  exist — legacy imports (tools/import_zipcodes.py) and shop edits
     *  win over the seed. One transaction; the ledger row records it. */
    static void seedZips(Connection c, long shopId)
            throws SQLException, IOException {
        if (recorded(c, ZIP_SEED_VERSION)) return;
        boolean autoCommit = c.getAutoCommit();
        c.setAutoCommit(false);
        int rows = 0;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                MigrationRunner.class.getResourceAsStream(ZIP_SEED_RESOURCE),
                StandardCharsets.UTF_8));
             var ps = c.prepareStatement("INSERT IGNORE INTO zip_codes"
                     + " (shop_id, zip_code, city, state, state_name)"
                     + " VALUES (?, ?, ?, ?, ?)")) {
            Set<String> seen = new HashSet<>();
            String line;
            int batch = 0;
            while ((line = in.readLine()) != null) {
                if (line.isBlank() || line.charAt(0) == '#') continue;
                String[] f = line.split(",", -1);
                if (f.length != 4 || !seen.add(f[0])) continue;
                ps.setLong(1, shopId);
                ps.setString(2, clamp(f[0], 20));
                ps.setString(3, clamp(f[1], 64));
                ps.setString(4, clamp(f[2], 8));
                ps.setString(5, clamp(f[3], 64));
                ps.addBatch();
                rows++;
                if (++batch % 500 == 0) ps.executeBatch();
            }
            ps.executeBatch();
            c.commit();
        } catch (SQLException | IOException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(autoCommit);
        }
        record(c, ZIP_SEED_VERSION);
        log.info("zip seed: {} US zip rows loaded for shop {}", rows, shopId);
    }

    private static String clamp(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static boolean recorded(Connection c, String version)
            throws SQLException {
        return EngineDb.querySingle(c,
                "SELECT 1 FROM schema_migrations WHERE version = ?",
                rs -> 1, version) != null;
    }

    private static void record(Connection c, String version)
            throws SQLException {
        EngineDb.exec(c, "INSERT INTO schema_migrations (version) VALUES (?)",
                version);
    }

    /** Probe: succeeds when the migration's effect is already present.
     *  A missing table or column raises SQLException on both MySQL
     *  (1146/1054) and H2 (42S02/42S22) — the pending case. */
    private static boolean present(Connection c, String probe) {
        try {
            EngineDb.querySingle(c, probe, rs -> 1);
            return true;
        } catch (SQLException e) {
            return false;
        }
    }
}

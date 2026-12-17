package net.errs.portable;

import com.healthmarketscience.jackcess.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/** Data-utilities import/wipe contract, isolated H2 only — never the
 *  dev MySQL database. Mirrors the EnginePortableTest/MigrationRunnerTest
 *  fixture pattern: fresh experiment-shaped shops, Jackcess MDB builders. */
class DataUtilityControllerTest {

    @TempDir Path dir;

    org.h2.jdbcx.JdbcDataSource ds;
    Path backups;

    @BeforeEach
    void fixture() throws Exception {
        ds = new org.h2.jdbcx.JdbcDataSource();
        // File-based like EnginePortableTest: the in-memory experiment
        // URL would vanish between connections (DB_CLOSE_DELAY unset).
        ds.setURL(PortableStore.url(dir));
        ds.setUser("sa");
        try (Connection c = ds.getConnection()) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            // One owner and one restricted clerk; permissions rows:
            // none for either, so the clerk is deny-all.
            net.errs.engine.EngineDb.exec(c,
                    "INSERT INTO shop_users (shop_id, username,"
                    + " password_hash, is_owner, active)"
                    + " VALUES (1,'owner','x',TRUE,TRUE)");
            net.errs.engine.EngineDb.exec(c,
                    "INSERT INTO shop_users (shop_id, username,"
                    + " password_hash, is_owner, active)"
                    + " VALUES (1,'clerk','x',FALSE,TRUE)");
        }
        backups = dir.resolve("backups");
    }

    @AfterEach
    void clearAuditActor() {
        net.errs.engine.EngineAudit.clear();
    }

    private DataUtilityController controller() {
        return controller(dir.resolve("backups"));
    }

    private DataUtilityController controller(Path backupsDir) {
        var shop = new net.errs.common.web.ShopContext(ds, 1);
        var permissions = new net.errs.common.security.UserPermissions(
                ds, null, shop);
        return new DataUtilityController(ds, permissions, shop,
                "", "", "", backupsDir);
    }

    private net.errs.common.security.DbUserDetailsService.AuthUser owner() {
        return net.errs.common.security.DbUserDetailsService.AuthUser.of(
                userId("owner"), "owner", 1, "x");
    }

    private net.errs.common.security.DbUserDetailsService.AuthUser clerk() {
        return net.errs.common.security.DbUserDetailsService.AuthUser.of(
                userId("clerk"), "clerk", 1, "x");
    }

    private long userId(String username) {
        try (Connection c = ds.getConnection()) {
            Long id = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT user_id FROM shop_users WHERE username = ?",
                    rs -> rs.getLong(1), username);
            return id == null ? -1 : id;
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
    }

    private Connection open() throws Exception {
        return ds.getConnection();
    }

    private Path mdb(String name, String company) throws Exception {
        Path source = dir.resolve(name);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            var customers = new TableBuilder("tblCustomers");
            customers.addColumn(new ColumnBuilder("CustomerID",
                    DataType.LONG));
            customers.addColumn(new ColumnBuilder("CompanyName",
                    DataType.TEXT));
            customers.toTable(db).addRow(43, company, null);
            var vehicles = new TableBuilder("tblVehicles");
            vehicles.addColumn(new ColumnBuilder("Vehicle ID",
                    DataType.LONG));
            vehicles.addColumn(new ColumnBuilder("CustomerID",
                    DataType.LONG));
            vehicles.toTable(db).addRow(17, 43);
            var orders = new TableBuilder("tblWorkorders");
            orders.addColumn(new ColumnBuilder("WorkorderID",
                    DataType.TEXT));
            orders.addColumn(new ColumnBuilder("CustomerID",
                    DataType.LONG));
            orders.addColumn(new ColumnBuilder("VehicleID",
                    DataType.LONG));
            orders.addColumn(new ColumnBuilder("Problem",
                    DataType.MEMO));
            orders.addColumn(new ColumnBuilder("Status",
                    DataType.TEXT));
            orders.addColumn(new ColumnBuilder("WOTotal",
                    DataType.MONEY));
            orders.toTable(db).addRow("17950", 43, 17, "Lights",
                    "Completed", new BigDecimal("128.0400"));
        }
        return source;
    }

    private MockMultipartFile upload(Path source) throws Exception {
        return new MockMultipartFile("database", "autosdata.mdb",
                "application/octet-stream", Files.readAllBytes(source));
    }

    private long count(Connection c, String table) throws Exception {
        try (var s = c.createStatement();
             var r = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            r.next();
            return r.getLong(1);
        }
    }

    // ---- wipe contract ----------------------------------------------

    @Test
    void wipeEmptiesBusinessRowsAndKeepsSeeds() throws Exception {
        Path source = mdb("wipe.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
        try (Connection c = open()) {
            assertFalse(ImportController.emptyShop(c),
                    "fixture must populate the shop before the wipe");
            long customers = count(c, "customers");
            assertEquals(1, customers);
        }
        String redirect = controller().wipeDatabase(owner(), "on",
                DataUtilityController.WIPE_TOKEN);
        assertTrue(redirect.contains("wiped=1"), redirect);
        assertTrue(redirect.contains("backup="), redirect);
        try (Connection c = open()) {
            assertTrue(ImportController.emptyShop(c),
                    "post-wipe emptyShop contract");
            // Seed set intact.
            assertEquals(1, count(c, "shops"));
            assertEquals(2, count(c, "shop_users"));
            assertTrue(count(c, "zip_codes") > 40000);
            assertTrue(count(c, "ledger_accounts") > 0);
            assertTrue(count(c, "schema_migrations") > 0);
            assertTrue(count(c, "shop_preferences") > 0);
            // Business rows gone.
            assertEquals(0, count(c, "customers"));
            assertEquals(0, count(c, "work_orders"));
            assertEquals(0, count(c, "mdb_source"));
            // Audit trail: one DB_WIPE row carrying the backup path.
            var audit = net.errs.engine.EngineDb.queryList(c,
                    "SELECT after_value FROM errs_audit_events"
                    + " WHERE action = 'DB_WIPE'",
                    rs -> rs.getString(1));
            assertEquals(1, audit.size());
            assertTrue(audit.getFirst().contains("backup="), audit.getFirst());
            assertTrue(audit.getFirst().contains("customers"),
                    audit.getFirst());
        }
        // A backup file exists and is non-empty.
        try (var files = Files.list(backups)) {
            var snapshot = files.toList();
            assertEquals(1, snapshot.size());
            assertTrue(Files.size(snapshot.getFirst()) > 0);
        }
    }

    @Test
    void wipeResetsIdentityCounters() throws Exception {
        Path source = mdb("counter.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
        controller().wipeDatabase(owner(), "on",
                DataUtilityController.WIPE_TOKEN);
        try (Connection c = open()) {
            long key = net.errs.engine.EngineDb.insertReturnKey(c,
                    "INSERT INTO customers(company_name) VALUES(?)",
                    "Fresh");
            assertEquals(1, key, "identity counter must restart at 1");
        }
    }

    @Test
    void wipeRefusesWhenBackupIsImpossible() throws Exception {
        Path source = mdb("refuse.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
        // A regular file where the backups directory must be created:
        // the backup fails, so the wipe must refuse with data intact.
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        DataUtilityController broken = controller(blocker.resolve("backups"));
        assertThrows(Exception.class, () -> broken.wipeDatabase(owner(),
                "on", DataUtilityController.WIPE_TOKEN));
        try (Connection c = open()) {
            assertEquals(1, count(c, "customers"),
                    "refused wipe must not delete anything");
            assertFalse(ImportController.emptyShop(c));
        }
    }

    @Test
    void wipeRequiresOwnerAndExactToken() throws Exception {
        Path source = mdb("gate.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
        // Anonymous and non-owner accounts are refused outright.
        assertThrows(ResponseStatusException.class,
                () -> controller().wipeDatabase(null, "on",
                        DataUtilityController.WIPE_TOKEN));
        var denied = assertThrows(ResponseStatusException.class,
                () -> controller().wipeDatabase(clerk(), "on",
                        DataUtilityController.WIPE_TOKEN));
        assertEquals(403, denied.getStatusCode().value());
        // Owner with a wrong or missing token: 400 Validation, nothing
        // deleted.
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().wipeDatabase(owner(), "on", "wipe"));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().wipeDatabase(owner(), null,
                        DataUtilityController.WIPE_TOKEN));
        try (Connection c = open()) {
            assertEquals(1, count(c, "customers"),
                    "rejected confirmations must not delete anything");
        }
        assertTrue(Files.notExists(backups)
                || countBackups() == 0,
                "refused confirmations must not even take a backup");
    }

    private long countBackups() throws Exception {
        if (!Files.isDirectory(backups)) return 0;
        try (var files = Files.list(backups)) {
            return files.count();
        }
    }

    // ---- import contract --------------------------------------------

    @Test
    void plainImportRefusesPopulatedShop() throws Exception {
        Path source = mdb("plain.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
        var state = assertThrows(net.errs.engine.ErrsException.State.class,
                () -> controller().importDatabase(owner(),
                        upload(source), "company"));
        assertTrue(state.getMessage().contains("Wipe & Import"),
                state.getMessage());
        try (Connection c = open()) {
            assertEquals(1, count(c, "customers"),
                    "refused import must not duplicate or delete rows");
        }
    }

    @Test
    void importRequiresOwnerAndValidUpload() throws Exception {
        Path source = mdb("valid.mdb", "Alpha");
        assertThrows(ResponseStatusException.class,
                () -> controller().importDatabase(clerk(),
                        upload(source), "company"));
        // Bad file suffix.
        var bad = new MockMultipartFile("database", "autosdata.txt",
                "text/plain", new byte[]{1});
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().importDatabase(owner(), bad,
                        "company"));
        // Empty file.
        var empty = new MockMultipartFile("database", "empty.mdb",
                "application/octet-stream", new byte[0]);
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().importDatabase(owner(), empty,
                        "company"));
        // Bad customer-name choice.
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().importDatabase(owner(),
                        upload(source), "both"));
        try (Connection c = open()) {
            assertTrue(ImportController.emptyShop(c));
        }
    }

    @Test
    void importRefusesWhenImportTablesAreMissing() throws Exception {
        Path source = mdb("nosupport.mdb", "Alpha");
        try (Connection c = open(); var s = c.createStatement()) {
            // errs_db_2 predates the portable baseline: the mdb_* ledger
            // tables do not exist there. The import must refuse before
            // touching anything.
            s.execute("DROP TABLE mdb_work_totals");
        }
        var state = assertThrows(net.errs.engine.ErrsException.State.class,
                () -> controller().importDatabase(owner(),
                        upload(source), "company"));
        assertTrue(state.getMessage().contains("mdb_work_totals"),
                state.getMessage());
        try (Connection c = open()) {
            assertTrue(ImportController.emptyShop(c));
        }
    }

    @Test
    void wipeImportReplacesDataAndAudits() throws Exception {
        Path first = mdb("first.mdb", "Alpha");
        Path second = mdb("second.mdb", "Beta");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, first, "company", 1);
        }
        String redirect = controller().wipeImport(owner(), upload(second),
                "person", "on", DataUtilityController.WIPE_TOKEN);
        assertTrue(redirect.contains("imported=1"), redirect);
        assertTrue(redirect.contains("wiped=1"), redirect);
        assertTrue(redirect.contains("backup="), redirect);
        try (Connection c = open()) {
            assertEquals("Beta", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT company_name FROM customers",
                    rs -> rs.getString(1)));
            assertEquals(1, count(c, "work_orders"));
            // The person reading: 'Beta' with no contact is a person.
            assertEquals("person", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT customer_kind FROM customers",
                    rs -> rs.getString(1)));
            assertEquals("person", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pref_value FROM shop_preferences"
                    + " WHERE shop_id = 1 AND pref_key ="
                    + " 'importCustomerNames'", rs -> rs.getString(1)));
            var audit = net.errs.engine.EngineDb.queryList(c,
                    "SELECT action FROM errs_audit_events"
                    + " WHERE action IN ('DB_WIPE','DB_IMPORT')"
                    + " ORDER BY action", rs -> rs.getString(1));
            assertTrue(audit.contains("DB_WIPE"), audit.toString());
            assertTrue(audit.contains("DB_IMPORT"), audit.toString());
        }
        assertTrue(countBackups() == 1);
    }

    @Test
    void wipeImportRefusesWithoutConfirmation() throws Exception {
        Path source = mdb("confirm.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().wipeImport(owner(), upload(source),
                        "company", "on", "WIPE "));
        try (Connection c = open()) {
            assertEquals(1, count(c, "customers"),
                    "unconfirmed wipe-import must not delete anything");
        }
    }

    @Test
    void wipeImportRefusesUnsupportedDatabaseBeforeWiping() throws Exception {
        Path source = mdb("unsupported.mdb", "Alpha");
        try (Connection c = open()) {
            AutosExchange.importSnapshot(c, source, "company", 1);
            try (var s = c.createStatement()) {
                s.execute("DROP TABLE mdb_baseline");
            }
        }
        var state = assertThrows(net.errs.engine.ErrsException.State.class,
                () -> controller().wipeImport(owner(), upload(source),
                        "company", "on",
                        DataUtilityController.WIPE_TOKEN));
        assertTrue(state.getMessage().contains("mdb_baseline"),
                state.getMessage());
        try (Connection c = open()) {
            assertEquals(1, count(c, "customers"),
                    "the support check must run BEFORE the wipe");
            assertEquals("Alpha", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT company_name FROM customers",
                    rs -> rs.getString(1)));
        }
        assertTrue(countBackups() == 0,
                "no backup (and certainly no wipe) without support");
    }

    // ---- served-shop scoping ----------------------------------------

    @Test
    void importStampsTheServedShopId() throws Exception {
        // The app profile serves shops other than the portable baseline
        // shop 1 (errs.shop-id). A second isolated database stands in
        // for shop 2's deployment.
        org.h2.jdbcx.JdbcDataSource other =
                new org.h2.jdbcx.JdbcDataSource();
        other.setURL(PortableStore.url(dir.resolve("shop2")));
        other.setUser("sa");
        try (Connection c = other.getConnection()) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            net.errs.engine.EngineDb.exec(c,
                    "INSERT INTO shops (shop_id, name) VALUES (2,'Second')");
        }
        var shop2 = new net.errs.common.web.ShopContext(other, 2);
        var permissions = new net.errs.common.security.UserPermissions(
                other, null, shop2);
        try (Connection c = other.getConnection()) {
            net.errs.engine.EngineDb.exec(c,
                    "INSERT INTO shop_users (shop_id, username,"
                    + " password_hash, is_owner, active)"
                    + " VALUES (2,'owner2','x',TRUE,TRUE)");
        }
        var controller = new DataUtilityController(other, permissions,
                shop2, "", "", "", dir.resolve("backups2"));
        Path source = mdb("shop2.mdb", "Gamma");
        controller.importDatabase(
                net.errs.common.security.DbUserDetailsService.AuthUser.of(
                        1, "owner2", 2, "x"),
                upload(source), "company");
        try (Connection c = other.getConnection()) {
            Long woShop = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT shop_id FROM work_orders", rs -> rs.getLong(1));
            assertEquals(2L, woShop.longValue(),
                    "work orders must land under the served shop");
            assertEquals("company", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT pref_value FROM shop_preferences"
                    + " WHERE shop_id = 2 AND pref_key ="
                    + " 'importCustomerNames'", rs -> rs.getString(1)));
        }
    }

    // ---- backup download (frmBackUp parity) -------------------------

    /** The portable H2 snapshot streams to the owner with the same
      *  fail-closed producer the wipe guard uses, and is audited. */
    @Test
    void backupDownloadStreamsTheH2Snapshot() throws Exception {
        var res = controller().downloadBackup(owner());
        assertEquals(org.springframework.http.HttpStatus.OK,
                res.getStatusCode());
        assertEquals(org.springframework.http.MediaType
                .APPLICATION_OCTET_STREAM,
                res.getHeaders().getContentType());
        String cd = res.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(cd);
        assertTrue(cd.startsWith("attachment;"), cd);
        assertTrue(cd.contains(".sql"), cd);
        assertTrue(res.getHeaders().getContentLength() > 0);
        String body = new String(res.getBody().getInputStream()
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("shop_users"),
                "the snapshot must carry the schema");
        try (Connection c = open()) {
            assertEquals(1L, net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM errs_audit_events WHERE"
                    + " shop_id = 1 AND action = 'BACKUP_DOWNLOAD'",
                    rs -> rs.getLong(1)).longValue(),
                    "the download is audited");
        }
    }

    /** Clerk and anonymous callers are refused before any file is
      *  produced (the shared-server refusal itself is exercised live
      *  on the dev instance — an H2 fixture cannot fake a second
      *  database product). */
    @Test
    void backupDownloadIsOwnerOnly() throws Exception {
        Path refused = dir.resolve("backups-refused");
        var controller = controller(refused);
        var ex = assertThrows(ResponseStatusException.class,
                () -> controller.downloadBackup(clerk()));
        assertEquals(403, ex.getStatusCode().value());
        assertThrows(ResponseStatusException.class,
                () -> controller.downloadBackup(null));
        assertFalse(Files.exists(refused),
                "a refused download produces no backup directory");
    }
}
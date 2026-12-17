package net.errs.portable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/** Data-utilities restore contract (frmRevBkp / frmUpdateData /
 *  frmImportArchive parity, kb/15), isolated H2 only — never the dev
 *  MySQL database. Same fixture pattern as DataUtilityControllerTest. */
class RestoreTest {

    @TempDir Path dir;

    org.h2.jdbcx.JdbcDataSource ds;
    Path backups;

    @BeforeEach
    void fixture() throws Exception {
        ds = new org.h2.jdbcx.JdbcDataSource();
        ds.setURL(PortableStore.url(dir));
        ds.setUser("sa");
        try (Connection c = ds.getConnection()) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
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
        var shop = new net.errs.common.web.ShopContext(ds, 1);
        var permissions = new net.errs.common.security.UserPermissions(
                ds, null, shop);
        return new DataUtilityController(ds, permissions, shop,
                "", "", "", backups);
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

    private void plantCustomer(String company) throws Exception {
        try (Connection c = ds.getConnection()) {
            net.errs.engine.EngineDb.exec(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", company);
        }
    }

    private int customerCount(String company) throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM customers WHERE company_name = ?",
                    rs -> rs.getLong(1), company);
            return n == null ? 0 : n.intValue();
        }
    }

    private int auditCount(String action) throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM errs_audit_events WHERE action = ?",
                    rs -> rs.getLong(1), action);
            return n == null ? 0 : n.intValue();
        }
    }

    /** Snapshot of the current database, exactly what the backup
     *  download streams (H2 SCRIPT TO). */
    private Path snapshot(String name) throws Exception {
        Path out = dir.resolve(name);
        try (Connection c = ds.getConnection();
             var s = c.createStatement()) {
            s.execute("SCRIPT TO '" + out + "'");
        }
        return out;
    }

    private MockMultipartFile upload(Path file) throws Exception {
        return new MockMultipartFile("snapshot", file.getFileName().toString(),
                "text/plain", Files.readAllBytes(file));
    }

    @Test
    void restoreReplaysBusinessRowsAndAudits() throws Exception {
        plantCustomer("R8 RESTORE FIXTURE");
        Path snap = snapshot("snap-good.sql");
        // the business row disappears (a wipe happened after the backup)
        try (Connection c = ds.getConnection()) {
            net.errs.engine.EngineDb.exec(c,
                    "DELETE FROM customers WHERE company_name = ?",
                    "R8 RESTORE FIXTURE");
        }
        assertEquals(0, customerCount("R8 RESTORE FIXTURE"));

        String redirect = controller().restoreDatabase(owner(),
                upload(snap), "on", "WIPE");

        assertTrue(redirect.contains("restored=1"), redirect);
        assertTrue(redirect.contains("backup="), redirect);
        assertEquals(1, customerCount("R8 RESTORE FIXTURE"),
                "snapshot row replayed");
        assertEquals(1, auditCount("DB_RESTORE"));
        // identity seed kept: the owner still exists
        assertEquals(1, userId("owner") > 0 ? 1 : 0);
    }

    @Test
    void restoreKeepsSeedAndAuditIdentity() throws Exception {
        // an audit event from before the snapshot survives the restore
        net.errs.engine.EngineAudit.bind(new net.errs.engine.EngineAudit
                .Actor(1, userId("owner"), "POST", "/probe"));
        try (Connection c = ds.getConnection()) {
            net.errs.engine.EngineAudit.detail(c, "R8_PRE_SNAPSHOT",
                    "shop/1", null, "keep me");
        }
        net.errs.engine.EngineAudit.clear();
        Path snap = snapshot("snap-seed.sql");
        // post-snapshot audit event: wiped along with business tables?
        // errs_audit_events is a SEED table — the restore keeps it.
        controller().restoreDatabase(owner(), upload(snap), "on", "WIPE");
        assertEquals(1, auditCount("R8_PRE_SNAPSHOT"),
                "seed audit events are never dropped by a restore");
        assertEquals(1, auditCount("DB_RESTORE"));
    }

    @Test
    void restoreIsOwnerAndTokenGated() throws Exception {
        plantCustomer("R8 GATE FIXTURE");
        Path snap = snapshot("snap-gate.sql");
        assertThrows(ResponseStatusException.class,
                () -> controller().restoreDatabase(clerk(),
                        upload(snap), "on", "WIPE"));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().restoreDatabase(owner(),
                        upload(snap), null, "WIPE"));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().restoreDatabase(owner(),
                        upload(snap), "on", "wipe"));
        assertEquals(1, customerCount("R8 GATE FIXTURE"),
                "gated restores delete nothing");
    }

    @Test
    void restoreRejectsNonSnapshotUploads() throws Exception {
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().restoreDatabase(owner(),
                        new MockMultipartFile("snapshot", "x.mdb",
                                "application/x", new byte[]{1}),
                        "on", "WIPE"));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> controller().restoreDatabase(owner(),
                        new MockMultipartFile("snapshot", "empty.sql",
                                "text/plain", new byte[0]),
                        "on", "WIPE"));
    }

    @Test
    void restoreRollsBackWhenTheSnapshotCannotReplay() throws Exception {
        plantCustomer("R8 ROLLBACK FIXTURE");
        Path bad = dir.resolve("bad.sql");
        Files.writeString(bad, "INSERT INTO r8_missing_table (x)"
                + " VALUES (1);\n", StandardCharsets.UTF_8);
        assertThrows(Exception.class,
                () -> controller().restoreDatabase(owner(),
                        upload(bad), "on", "WIPE"));
        assertEquals(1, customerCount("R8 ROLLBACK FIXTURE"),
                "failed replay rolls the whole restore back");
    }

    @Test
    void restoreIsFailClosedWithoutABackup() throws Exception {
        plantCustomer("R8 NOBACKUP FIXTURE");
        Path snap = snapshot("snap-nobackup.sql");
        // backups dir occupied by a regular file: createDirectories
        // fails, so no backup can be produced and nothing is deleted.
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "x", StandardCharsets.UTF_8);
        var shop = new net.errs.common.web.ShopContext(ds, 1);
        var permissions = new net.errs.common.security.UserPermissions(
                ds, null, shop);
        var blocked = new DataUtilityController(ds, permissions, shop,
                "", "", "", blocker);
        assertThrows(Exception.class,
                () -> blocked.restoreDatabase(owner(),
                        upload(snap), "on", "WIPE"));
        assertEquals(1, customerCount("R8 NOBACKUP FIXTURE"));
    }

    @Test
    void splitterHandlesCommentsQuotesAndEscapes() {
        List<String> stmts = DataUtilityController.splitStatements(
                ";Script type=demo\n"
                + "INSERT INTO t (a) VALUES ('x;y');\n"
                + "INSERT INTO t (a) VALUES ('it''s; ok');\n"
                + "-- comment\n"
                + "INSERT INTO t (a) VALUES ('multi\nline;');\n");
        assertEquals(3, stmts.size());
        assertEquals("INSERT INTO t (a) VALUES ('x;y')", stmts.get(0));
        assertEquals("INSERT INTO t (a) VALUES ('it''s; ok')",
                stmts.get(1));
        assertTrue(stmts.get(2).contains("multi\nline;"));
        assertEquals("t", DataUtilityController.insertTarget(
                "INSERT INTO PUBLIC.t (a) VALUES (1)"));
        assertNull(DataUtilityController.insertTarget(
                "INSERT INTO (weird) VALUES (1)"));
    }
}

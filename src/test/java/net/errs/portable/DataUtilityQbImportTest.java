package net.errs.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * frmImportFromQB (kb/15) controller contract: the owner-gated
 * /system/data-utilities/qb-import endpoint. Isolated H2 only — never
 * the shared dev database — mirroring the DataUtilityControllerTest
 * fixture pattern (PortableStore.initialize + MigrationRunner).
 */
class DataUtilityQbImportTest {

    @TempDir
    java.nio.file.Path dir;

    org.h2.jdbcx.JdbcDataSource ds;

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
            // The export's interfaces-tab labels: the import inverts
            // the SAME map (slot -> code via EngineHolder defaults).
            String[][] kv = {
                {"qbAccountsReceivable", "Accounts Receivable"},
                {"qbLaborIncome", "Labor Income"},
                {"qbTaxesPaid", "Sales Tax Payable"},
                {"qbOtherIncome", "Other Income"},
            };
            for (String[] p : kv) {
                EngineDb.exec(c, "INSERT INTO shop_preferences (shop_id,"
                        + " pref_key, pref_value) VALUES (1, ?, ?)",
                        p[0], p[1]);
            }
        }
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
                "", "", "", dir.resolve("backups"));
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
            Long id = EngineDb.querySingle(c,
                    "SELECT user_id FROM shop_users WHERE username = ?",
                    rs -> rs.getLong(1), username);
            return id == null ? -1 : id;
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
    }

    private static MockMultipartFile upload(String name, byte[] bytes) {
        return new MockMultipartFile("iifFile", name,
                "application/octet-stream", bytes);
    }

    /** Minimal reordered-header IIF (the reader decodes by the file's
     *  own field map): TRNS +100.00 on AR against a -100.00 labor SPL. */
    private static final String BALANCED_IIF = String.join("\r\n",
            "!TRNS\tTRNSID\tTRNSTYPE\tDATE\tACCNT\tNAME\tAMOUNT\tDOCNUM\t"
                    + "MEMO",
            "!SPL\tSPLID\tTRNSTYPE\tDATE\tACCNT\tNAME\tAMOUNT\tDOCNUM\t"
                    + "MEMO",
            "!ENDTRNS",
            "TRNS\t1\tGENERAL JOURNAL\t12/01/26\tAccounts Receivable\t"
                    + "Alice\t100.00\tQBH-1\t",
            "SPL\t1\tGENERAL JOURNAL\t12/01/26\tLabor Income\t\t"
                    + "-100.00\tQBH-1\t",
            "ENDTRNS",
            "") + "\r\n";

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private long countEntries() throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " journal_entries WHERE shop_id = 1 AND source_kind ="
                    + " 'qb_iif_import'", rs -> rs.getLong(1));
            return n == null ? 0 : n;
        }
    }

    private long countAudit() throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " errs_audit_events WHERE shop_id = 1 AND action ="
                    + " 'QB_IIF_IMPORT'", rs -> rs.getLong(1));
            return n == null ? 0 : n;
        }
    }

    // ---- happy path --------------------------------------------------

    @Test
    void qbImportPostsBalancedEntriesAndAudits() throws Exception {
        String redirect = controller().importQbIif(owner(),
                upload("qb.iif", bytes(BALANCED_IIF)));
        assertTrue(redirect.contains("tab=qb-import"), redirect);
        assertTrue(redirect.contains("qbimport=1"), redirect);
        assertTrue(redirect.contains("transactions=1"), redirect);
        assertTrue(redirect.contains("dedup=docnum"), redirect);

        try (Connection c = ds.getConnection()) {
            long entryId = EngineDb.querySingle(c, "SELECT journal_entry_id"
                    + " FROM journal_entries WHERE shop_id = 1 AND source"
                    + "_kind = 'qb_iif_import'", rs -> rs.getLong(1));
            assertEquals("QBH-1", EngineDb.querySingle(c,
                    "SELECT source_reference FROM journal_entries WHERE"
                    + " journal_entry_id = ?", rs -> rs.getString(1),
                    entryId));
            // Balanced double entry: AR debit vs labor credit.
            var sums = EngineDb.querySingle(c, "SELECT SUM(debit),"
                    + " SUM(credit) FROM journal_lines WHERE"
                    + " journal_entry_id = ?", rs -> new Object[]{
                            rs.getBigDecimal(1), rs.getBigDecimal(2)},
                    entryId);
            assertEquals(0, ((java.math.BigDecimal) sums[0])
                    .compareTo((java.math.BigDecimal) sums[1]),
                    "entry must balance");
            // Audit row: file name + transaction count + user.
            var audit = EngineDb.querySingle(c, "SELECT before_value,"
                    + " after_value, actor_user_id FROM errs_audit_events"
                    + " WHERE shop_id = 1 AND action = 'QB_IIF_IMPORT'",
                    rs -> new Object[]{rs.getString(1), rs.getString(2),
                            rs.getLong(3)});
            assertTrue(String.valueOf(audit[0]).contains("qb.iif"),
                    "file name in audit: " + audit[0]);
            assertTrue(String.valueOf(audit[1]).contains("transactions=1"),
                    "transaction count in audit: " + audit[1]);
            assertEquals(userId("owner"), ((Number) audit[2]).longValue());
        }
    }

    // ---- gating + upload validation -----------------------------------

    @Test
    void qbImportIsOwnerOnly() throws Exception {
        var denied = assertThrows(ResponseStatusException.class,
                () -> controller().importQbIif(clerk(),
                        upload("qb.iif", bytes(BALANCED_IIF))));
        assertEquals(403, denied.getStatusCode().value());
        assertThrows(ResponseStatusException.class,
                () -> controller().importQbIif(null,
                        upload("qb.iif", bytes(BALANCED_IIF))));
        assertEquals(0, countEntries(),
                "a refused caller imports nothing");
        assertEquals(0, countAudit());
    }

    @Test
    void qbImportRejectsNonIifAndEmptyUploads() throws Exception {
        var wrongSuffix = assertThrows(ErrsException.Validation.class,
                () -> controller().importQbIif(owner(),
                        upload("qb.txt", bytes(BALANCED_IIF))));
        assertTrue(wrongSuffix.getMessage().contains(".iif"),
                wrongSuffix.getMessage());
        var empty = assertThrows(ErrsException.Validation.class,
                () -> controller().importQbIif(owner(),
                        upload("empty.iif", new byte[0])));
        assertTrue(empty.getMessage().contains(".iif"),
                empty.getMessage());
        assertEquals(0, countEntries());
    }

    // ---- fail-closed guards -------------------------------------------

    @Test
    void qbImportRejectsTamperedFileWithNoWrites() throws Exception {
        String tampered = BALANCED_IIF.replace("-100.00", "-90.00");
        var e = assertThrows(ErrsException.Validation.class,
                () -> controller().importQbIif(owner(),
                        upload("tampered.iif", bytes(tampered))));
        assertTrue(e.getMessage().contains("unbalanced"), e.getMessage());
        assertTrue(e.getMessage().contains("line 4"), e.getMessage());
        assertEquals(0, countEntries(),
                "a rejected file must not write entries");
        assertEquals(0, countAudit(),
                "a rejected file must not write audit rows");
    }

    @Test
    void qbImportDuplicateReimportIsRefused() throws Exception {
        controller().importQbIif(owner(), upload("first.iif",
                bytes(BALANCED_IIF)));
        var e = assertThrows(ErrsException.Duplicate.class,
                () -> controller().importQbIif(owner(),
                        upload("again.iif", bytes(BALANCED_IIF))));
        assertTrue(e.getMessage().contains("qb_iif_import/QBH-1"),
                e.getMessage());
        assertEquals(1, countEntries(),
                "the duplicate must write nothing");
        assertEquals(1, countAudit(),
                "the rolled-back import must leave no audit row");
    }
}
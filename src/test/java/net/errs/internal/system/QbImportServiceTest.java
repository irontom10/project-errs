package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * frmImportFromQB (kb/15) — QbImportService: the import mirror of the
 * frmQBExport surface. The writer's own output (QbIif.write over
 * ExportTx) must land in the engine journal as balanced, shop-scoped,
 * double-entry rows through the ONE accounting implementation
 * (JournalPoster); duplicate re-imports are Duplicate with zero
 * partial writes; tampered (imbalanced), malformed, label-unresolvable
 * and empty files fail closed with Validation before the database is
 * touched. Fixtures are created per test and DELETED in @AfterEach
 * (children first): this lane proves zero residue on the disposable
 * errs_db_2.
 */
class QbImportServiceTest {

    private TestEnv.Env env;
    private TestEnv.Handles h;
    private DataSource ds;
    private ShopContext shop;
    private QbImportService imports;

    /** Every shop this test class created — @AfterEach purges all,
     *  including each env's customer/vendor/parts fixtures. */
    private final List<TestEnv.Handles> envHandles = new ArrayList<>();

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        env.engine().accounts(); // force account-map load
        ds = TestEnv.dataSource();
        shop = new ShopContext(ds, h.shopId());
        envHandles.add(h);
        imports = new QbImportService(ds, shop);
        // Production controllers bind the audit actor per request; the
        // import writes its audit row through EngineAudit.detail.
        EngineAudit.bind(new EngineAudit.Actor(h.shopId(), 7L, "POST",
                "/system/data-utilities/qb-import"));
    }

    @AfterEach
    void tearDown() throws Exception {
        EngineAudit.clear();
        for (TestEnv.Handles hh : envHandles) {
            long shopId = hh.shopId();
            exec("DELETE FROM journal_lines WHERE journal_entry_id IN"
                    + " (SELECT journal_entry_id FROM journal_entries"
                    + " WHERE shop_id = ?)", shopId);
            exec("DELETE FROM journal_entries WHERE shop_id = ?", shopId);
            exec("DELETE FROM errs_audit_events WHERE shop_id = ?", shopId);
            exec("DELETE FROM shop_preferences WHERE shop_id = ?", shopId);
            exec("DELETE FROM ledger_accounts WHERE shop_id = ?", shopId);
            exec("DELETE FROM stock_locations WHERE shop_id = ?", shopId);
            exec("DELETE FROM customers WHERE customer_id = ?",
                    hh.customerId());
            exec("DELETE FROM vendors WHERE vendor_id = ?", hh.vendorId());
            exec("DELETE FROM parts WHERE part_id IN (?, ?)",
                    hh.partStockId(), hh.partNonStockId());
            exec("DELETE FROM shops WHERE shop_id = ?", shopId);
        }
        envHandles.clear();
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, sql, args);
        }
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    // ------------------------------------------------------------------
    // fixture helpers
    // ------------------------------------------------------------------

    private void seedQbAccounts() throws Exception {
        String[][] kv = {
            {"qbAccountsReceivable", "Accounts Receivable"},
            {"qbChecking", "Checking"},
            {"qbLaborIncome", "Labor Income"},
            {"qbInventoryIncome", "Parts Income"},
            {"qbSubletIncome", "Sublet Income"},
            {"qbShopIncome", "Shop Income"},
            {"qbTaxesPaid", "Sales Tax Payable"},
            {"qbOtherIncome", "Other Income"},
        };
        try (Connection c = ds.getConnection()) {
            for (String[] p : kv) {
                EngineDb.exec(c, "INSERT INTO shop_preferences (shop_id,"
                        + " pref_key, pref_value) VALUES (?, ?, ?)",
                        h.shopId(), p[0], p[1]);
            }
        }
    }

    /** The export's own label map (qbLabels over the seeded prefs). */
    private Map<String, String> qbLabels() throws Exception {
        try (Connection c = ds.getConnection()) {
            return InterchangeExportService.qbLabels(c, h.shopId());
        }
    }

    private static InterchangeExportService.ExportTx exportTx(
            long id, String wo, String customer, String plate, String total,
            String drSlot, String labor, String parts, String sublet,
            String shopSupplies, String tax, String discount) {
        return new InterchangeExportService.ExportTx(id, wo,
                LocalDate.of(2026, 12, 1), customer, plate, d(total),
                drSlot, d(labor), d(parts), d(sublet), d(shopSupplies),
                d(tax), d(discount));
    }

    /** Minimal reordered-header file (the reader decodes by the file's
     *  OWN field map): TRNSID TRNSTYPE DATE ACCNT NAME AMOUNT DOCNUM
     *  MEMO — 8 fields + keyword = 9 columns per row. */
    private static final String MIN_HEADERS = String.join("\r\n",
            "!TRNS\tTRNSID\tTRNSTYPE\tDATE\tACCNT\tNAME\tAMOUNT\tDOCNUM\t"
                    + "MEMO",
            "!SPL\tSPLID\tTRNSTYPE\tDATE\tACCNT\tNAME\tAMOUNT\tDOCNUM\t"
                    + "MEMO",
            "!ENDTRNS");

    private static String row(String keyword, String id, String date,
                              String acct, String name, String amount,
                              String docnum, String memo) {
        return String.join("\t", keyword, id, "GENERAL JOURNAL", date,
                acct, name, amount, docnum, memo);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private record LineInfo(long accountId, String code, BigDecimal debit,
                            BigDecimal credit, String description) {}

    /** Journal lines of one entry joined to their account codes. */
    private List<LineInfo> linesOf(long entryId) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT l.ledger_account_id, a.account_code, l.debit,"
                    + " l.credit, l.description FROM journal_lines l"
                    + " JOIN ledger_accounts a"
                    + " ON a.ledger_account_id = l.ledger_account_id"
                    + " WHERE l.journal_entry_id = ? ORDER BY"
                    + " l.line_number",
                    (EngineDb.RowMapper<LineInfo>) rs -> new LineInfo(
                            rs.getLong(1), rs.getString(2),
                            rs.getBigDecimal(3), rs.getBigDecimal(4),
                            rs.getString(5)),
                    entryId);
        }
    }

    private long countEntries(long shopId) throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " journal_entries WHERE shop_id = ? AND source_kind ="
                    + " ?", rs -> rs.getLong(1), shopId,
                    QbImportService.SOURCE_KIND);
            return n == null ? 0 : n;
        }
    }

    private long auditCount(String action) throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " errs_audit_events WHERE shop_id = ? AND action = ?",
                    rs -> rs.getLong(1), h.shopId(), action);
            return n == null ? 0 : n;
        }
    }

    // ------------------------------------------------------------------
    // happy path: the writer's own output round-trips into the journal
    // ------------------------------------------------------------------

    @Test
    void writerOutputImportsIntoBalancedShopScopedJournal()
            throws Exception {
        seedQbAccounts();
        // tx1: AR debit with parts/labor/tax credits + a positive
        // discount balancing row (the writer's discount shape).
        // tx2: checking-debit labor-only transaction.
        List<InterchangeExportService.ExportTx> txs = List.of(
                exportTx(1, "QBI-1", "Alice Auto", "ABC-1234", "153.63",
                        "ar", "100.00", "50.00", "0", "0", "13.63",
                        "10.00"),
                exportTx(2, "QBI-2", "Bob's \"Garage\"", "XYZ-9", "81.00",
                        "checking", "81.00", "0", "0", "0", "0", "0"));
        LocalDate exportDate = TestEnv.dbToday();
        String body = QbIif.write(txs, qbLabels(), exportDate);

        QbImportService.ImportOutcome out = imports.importIif(
                bytes(body), "QBI-Export.iif", 7L);

        assertEquals(2, out.transactions());
        assertEquals("docnum", out.dedupMode(),
                "every TRNS carries a unique DOCNUM");
        assertEquals("QBI-Export.iif", out.fileName());
        assertEquals(16, out.fileHash().length());
        assertEquals(2, out.entryIds().size());

        // Both entries: posted, shop-scoped, keyed by the WO numbers,
        // dated the file's TRNS date, described by the legacy MEMO.
        try (Connection c = ds.getConnection()) {
            for (int i = 0; i < 2; i++) {
                Map<String, Object> m = EngineDb.queryRow(c,
                        "SELECT * FROM journal_entries WHERE"
                        + " journal_entry_id = ?", out.entryIds().get(i));
                assertNotNull(m, "entry " + out.entryIds().get(i)
                        + " must exist");
                assertEquals(h.shopId(),
                        ((Number) m.get("shop_id")).longValue());
                assertEquals("posted", m.get("status"));
                assertEquals(exportDate,
                        ((java.sql.Date) m.get("entry_date")).toLocalDate());
                assertEquals("QBI-" + (i + 1), m.get("source_reference"));
            }
            Map<String, Object> e1 = EngineDb.queryRow(c,
                    "SELECT description FROM journal_entries WHERE"
                    + " journal_entry_id = ?", out.entryIds().get(0));
            assertEquals("WO # QBI-1  Alice Auto  ABC-1234",
                    e1.get("description"),
                    "the writer's MEMO shape becomes the entry description");
        }

        // Entry 1: AR dr 153.63 + discount dr 10.00 against parts/labor/
        // tax credits — balanced, and every line on a slot-mapped account.
        List<LineInfo> l1 = linesOf(out.entryIds().get(0));
        assertEquals(5, l1.size(),
                "zero-amount SPL rows (sublet, shop) are dropped");
        BigDecimal dr1 = BigDecimal.ZERO;
        BigDecimal cr1 = BigDecimal.ZERO;
        for (LineInfo l : l1) {
            dr1 = dr1.add(l.debit());
            cr1 = cr1.add(l.credit());
        }
        assertEquals(0, dr1.compareTo(cr1),
                "entry 1 must balance: dr=" + dr1 + " cr=" + cr1);
        Map<String, BigDecimal> byCode1 = new LinkedHashMap<>();
        for (LineInfo l : l1) {
            byCode1.merge(l.code() + (l.debit().signum() > 0 ? ":dr"
                    : ":cr"), l.debit().add(l.credit()), BigDecimal::add);
        }
        assertEquals(0, d("153.63").compareTo(byCode1.get("1040:dr")),
                "TRNS label 'Accounts Receivable' -> AR 1040 debit");
        assertEquals(0, d("10.00").compareTo(byCode1.get("3090:dr")),
                "positive discount SPL -> Discounts 3090 debit");
        assertEquals(0, d("50.00").compareTo(byCode1.get("3060:cr")),
                "parts SPL -> 3060 credit");
        assertEquals(0, d("100.00").compareTo(byCode1.get("3020:cr")),
                "labor SPL -> 3020 credit");
        assertEquals(0, d("13.63").compareTo(byCode1.get("2030:cr")),
                "tax SPL -> 2030 credit");

        // Entry 2: checking dr against labor cr.
        List<LineInfo> l2 = linesOf(out.entryIds().get(1));
        assertEquals(2, l2.size());
        assertEquals("1000", l2.get(0).code(), "TRNS debit on Checking");
        assertEquals(0, d("81.00").compareTo(l2.get(0).debit()));
        assertEquals("3020", l2.get(1).code());
        assertEquals(0, d("81.00").compareTo(l2.get(1).credit()));

        // Audit row: file name, transaction count, import user.
        assertEquals(1, auditCount(QbImportService.AUDIT_ACTION));
        try (Connection c = ds.getConnection()) {
            Map<String, Object> a = EngineDb.queryRow(c,
                    "SELECT * FROM errs_audit_events WHERE shop_id = ?"
                    + " AND action = ?", h.shopId(),
                    QbImportService.AUDIT_ACTION);
            assertEquals(7L, ((Number) a.get("actor_user_id")).longValue());
            assertTrue(String.valueOf(a.get("before_value"))
                    .contains("QBI-Export.iif"), "file name in audit");
            String after = String.valueOf(a.get("after_value"));
            assertTrue(after.contains("transactions=2"),
                    "transaction count in audit: " + after);
            assertTrue(after.contains("dedup=docnum"),
                    "dedup mode in audit: " + after);
            assertTrue(after.contains("user=7"), "user in audit: " + after);
        }

        // Shop scoping: a second shop carries no imported entries.
        TestEnv.Env other = TestEnv.newEnv();
        envHandles.add(other.handles());
        assertEquals(0, countEntries(other.handles().shopId()),
                "import must never touch other shops");
    }

    // ------------------------------------------------------------------
    // duplicate-import protection
    // ------------------------------------------------------------------

    @Test
    void reimportSameFileIsDuplicateWithNoPartialWrites() throws Exception {
        String body = MIN_HEADERS + "\r\n"
                + row("TRNS", "1", "12/01/26", "Accounts Receivable",
                        "Alice", "100.00", "QBI-DUP", "")
                + "\r\n"
                + row("SPL", "1", "12/01/26", "Labor", "", "-100.00",
                        "QBI-DUP", "")
                + "\r\nENDTRNS";
        QbImportService.ImportOutcome out = imports.importIif(
                bytes(body), "first.iif", 7L);
        assertEquals(1, out.transactions());

        ErrsException.Duplicate e = assertThrows(
                ErrsException.Duplicate.class,
                () -> imports.importIif(bytes(body), "again.iif", 7L));
        assertTrue(e.getMessage().contains("qb_iif_import/QBI-DUP"),
                "Duplicate must name the keyed reference: "
                        + e.getMessage());
        assertEquals(1, countEntries(h.shopId()),
                "the duplicate import must write nothing");
        assertEquals(1, auditCount(QbImportService.AUDIT_ACTION),
                "the rolled-back import must leave no audit row");
    }

    @Test
    void hashModeProtectsFilesWithoutDocnum() throws Exception {
        String bodyA = MIN_HEADERS + "\r\n"
                + row("TRNS", "1", "12/01/26", "ACCOUNTS RECEIVABLE",
                        "Alice", "100.00", "", "")
                + "\r\n"
                + row("SPL", "1", "12/01/26", "labor", "", "-100.00",
                        "", "")
                + "\r\nENDTRNS";
        QbImportService.ImportOutcome a = imports.importIif(
                bytes(bodyA), "nodoc.iif", 7L);
        assertEquals("hash", a.dedupMode(),
                "a DOCNUM-less file falls back to content-hash keys");
        // Ledger-name fallback: 'ACCOUNTS RECEIVABLE' matches the seeded
        // ledger_accounts.name; 'labor' matches the slot fallback label.
        List<LineInfo> lines = linesOf(a.entryIds().getFirst());
        assertEquals(2, lines.size());
        assertEquals("1040", lines.get(0).code());
        assertEquals("3020", lines.get(1).code());
        assertTrue(a.entryIds().getFirst() > 0);

        // Same bytes again -> Duplicate (content-hash protection).
        ErrsException.Duplicate e = assertThrows(
                ErrsException.Duplicate.class,
                () -> imports.importIif(bytes(bodyA), "nodoc.iif", 7L));
        assertTrue(e.getMessage().contains("qb_iif_import/"
                + a.fileHash() + "-1"), "hash-keyed reference: "
                + e.getMessage());

        // Different content (amounts on both sides) -> a separate
        // import: hash mode protects the FILE, not the shape.
        String bodyB = bodyA.replace("100.00", "101.00")
                .replace("-100.00", "-101.00");
        assertNotEquals(a.fileHash(),
                sha8(bytes(bodyB)), "fixture must differ");
        QbImportService.ImportOutcome b = imports.importIif(
                bytes(bodyB), "nodoc-v2.iif", 7L);
        assertEquals(1, b.transactions());
        assertEquals(2, countEntries(h.shopId()));
        assertNotEquals(a.fileHash(), b.fileHash());
    }

    private static String sha8(byte[] bytes) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance(
                    "SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------
    // fail-closed guards: nothing reaches the database
    // ------------------------------------------------------------------

    @Test
    void tamperedImbalancedFileIsRejectedBeforeAnyWrite()
            throws Exception {
        // The tampered shape: TRNS +100.00 against SPL -90.00.
        String body = MIN_HEADERS + "\r\n"
                + row("TRNS", "1", "12/01/26", "Accounts Receivable",
                        "Alice", "100.00", "QBI-T", "")
                + "\r\n"
                + row("SPL", "1", "12/01/26", "Labor", "", "-90.00",
                        "QBI-T", "")
                + "\r\nENDTRNS";
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> imports.importIif(bytes(body), "tampered.iif", 7L));
        assertTrue(e.getMessage().contains("unbalanced"),
                "reason: " + e.getMessage());
        assertTrue(e.getMessage().contains("line 4"),
                "line number: " + e.getMessage());
        assertTrue(e.getMessage().contains("10.00"),
                "residual sum: " + e.getMessage());
        assertEquals(0, countEntries(h.shopId()),
                "a rejected file must not write entries");
        assertEquals(0, auditCount(QbImportService.AUDIT_ACTION),
                "a rejected file must not write audit rows");
    }

    @Test
    void unresolvableLabelsFailClosedListingAllOffenders()
            throws Exception {
        // No QB prefs seeded: labels fall back to slot names, so
        // 'Labor' resolves — 'Mystery One'/'Mystery Two' do not, and
        // 'SALES TAX PAYABLE' resolves through the ledger-name
        // fallback. Both offenders must be listed in ONE error.
        String body = MIN_HEADERS + "\r\n"
                + row("TRNS", "1", "12/01/26", "Mystery One", "Alice",
                        "100.00", "QBI-X", "")
                + "\r\n"
                + row("SPL", "1", "12/01/26", "Labor", "", "-100.00",
                        "QBI-X", "")
                + "\r\nENDTRNS\r\n"
                + row("TRNS", "2", "12/01/26", "Mystery Two", "Bob",
                        "50.00", "QBI-Y", "")
                + "\r\n"
                + row("SPL", "2", "12/01/26", "SALES TAX PAYABLE", "",
                        "-50.00", "QBI-Y", "")
                + "\r\nENDTRNS";
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> imports.importIif(bytes(body), "labels.iif", 7L));
        assertTrue(e.getMessage().contains("Mystery One"),
                "offender 1: " + e.getMessage());
        assertTrue(e.getMessage().contains("Mystery Two"),
                "offender 2: " + e.getMessage());
        assertTrue(e.getMessage().contains("Nothing was imported"),
                "fail-closed wording: " + e.getMessage());
        assertEquals(0, countEntries(h.shopId()),
                "resolution must complete before ANY posting");
        assertEquals(0, auditCount(QbImportService.AUDIT_ACTION));
    }

    @Test
    void incompleteAccountMapFailsClosedWithValidation() throws Exception {
        // An inactive slot code makes AccountMap.load throw Mapping;
        // the import must surface it as Validation (400), never 500.
        exec("UPDATE ledger_accounts SET active = FALSE WHERE shop_id = ?"
                + " AND account_code = '3020'", h.shopId());
        String body = MIN_HEADERS + "\r\n"
                + row("TRNS", "1", "12/01/26", "Accounts Receivable",
                        "Alice", "100.00", "QBI-M", "")
                + "\r\n"
                + row("SPL", "1", "12/01/26", "Labor", "", "-100.00",
                        "QBI-M", "")
                + "\r\nENDTRNS";
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> imports.importIif(bytes(body), "map.iif", 7L));
        assertTrue(e.getMessage().contains("account map incomplete"),
                "guard wording: " + e.getMessage());
        assertEquals(0, countEntries(h.shopId()));
    }

    @Test
    void headerOnlyFileIsRejectedAsNoTransactions() throws Exception {
        seedQbAccounts();
        String body = QbIif.write(List.of(), qbLabels(),
                TestEnv.dbToday());
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> imports.importIif(bytes(body), "empty.iif", 7L));
        assertTrue(e.getMessage().contains("no transactions"),
                "guard wording: " + e.getMessage());
        assertEquals(0, countEntries(h.shopId()));
        assertEquals(0, auditCount(QbImportService.AUDIT_ACTION));
    }
}
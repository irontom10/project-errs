package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * frmQBExport / frmQBUnckeck / frmPeachExport parity
 * (kb/07-vm-lab.md QB export live-verified; corpus 84926/85436;
 * kb/08 §7): the export file is built from the engine journal
 * (never fabricated), every QB transaction sums to zero, the sent
 * flag is the only database write and is audited, the undo clears
 * the flag with its own audit trail, the legacy selection filters
 * (previously sent / unpaid AR) behave as live-verified, and the
 * whole surface is shop-scoped.
 */
class InterchangeExportTest {

    private TestEnv.Env env;
    private final List<TestEnv.Env> extraEnvs = new ArrayList<>();
    private TestEnv.Handles h;
    private DataSource ds;
    private ShopContext shop;
    private InterchangeExportService exports;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        env = TestEnv.newEnv();
        h = env.handles();
        env.engine().accounts();
        ds = TestEnv.dataSource();
        shop = new ShopContext(ds, h.shopId());
        env.engine().accounts(); // force account-map load
        exports = new InterchangeExportService(ds, shop, tempDir);
        // Production controllers bind the audit actor per request
        // (InterchangePageController.bindActor); mirror that here.
        net.errs.engine.EngineAudit.bind(new net.errs.engine.EngineAudit
                .Actor(h.shopId(), 7L, "POST", "/system/qb-export"));
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() throws Exception {
        net.errs.engine.EngineAudit.clear();
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    /** Completed WO with labor + taxable parts (the legacy export
     *  population shape: finished, invoiced, journal posted). The
     *  issued invoice is paid so the WO stays in the BASE export set
     *  (the legacy base excludes UnPaid AR — live WO 17948 rule);
     *  pass unpaid=true to keep it on the UnPaid-AR side. */
    private Completion completedWo(String num, String labor, String parts,
                                   String taxRate, boolean taxExempt)
            throws Exception {
        Completion comp = completedWo(num, labor, parts, taxRate,
                taxExempt, true);
        return comp;
    }

    private Completion completedWo(String num, String labor, String parts,
                                   String taxRate, boolean taxExempt,
                                   boolean paid) throws Exception {
        long wo = env.engine().workOrders().createWo(num, h.customerId(),
                null, null, taxRate == null ? null : d(taxRate), taxExempt,
                "diag", null);
        env.engine().workOrders().addLabor(wo, "diagnostic", d("1"),
                d(labor), true, null, null, true);
        if (parts != null) {
            env.engine().workOrders().addPart(wo, null, null, "DEF002",
                    d("1"), d(parts), d("10.00"), BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, true, false);
        }
        Completion comp = env.engine().workOrders().complete(wo, true,
                "CREDIT", "13");
        if (paid) {
            env.engine().ar().postPayment(h.customerId(),
                    comp.totals().grandTotal(), "CHECK", TestEnv.dbNow(),
                    "RCT-" + num, List.of(new net.errs.engine.ar.ArService
                            .Allocation(comp.invoiceId(),
                                    comp.totals().grandTotal())));
        }
        return comp;
    }

    private void seedQbAccounts() {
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
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- helpers ----------------------------------------------------------

    private static String unquote(String s) {
        String t = s.trim();
        return t.startsWith("\"") && t.endsWith("\"")
                ? t.substring(1, t.length() - 1).replace("\"\"", "\"")
                : t;
    }

    /** Per-DOCNUM zero-sum check: TRNS amount + all SPL amounts == 0. */
    private static void assertBalancedIif(String body) {
        Map<String, BigDecimal> sums = new HashMap<>();
        for (String raw : body.split("\r\n")) {
            if (raw.isEmpty() || raw.startsWith("!") || raw.equals("ENDTRNS"))
                continue;
            String[] f = raw.split("\t", -1);
            assertEquals(23, f.length, "row must carry keyword + 22 fields");
            BigDecimal amount = new BigDecimal(f[7].trim());
            sums.merge(unquote(f[8]), amount, BigDecimal::add); // DOCNUM
        }
        assertFalse(sums.isEmpty(), "no transactions parsed");
        for (Map.Entry<String, BigDecimal> e : sums.entrySet()) {
            assertEquals(0, BigDecimal.ZERO.compareTo(e.getValue()),
                    "transaction " + e.getKey() + " must sum to zero, was "
                    + e.getValue());
        }
    }

    private int markCount(String system) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " export_marks WHERE shop_id = ? AND system_code = ?"
                    + " AND undone_at IS NULL", rs -> rs.getLong(1),
                    h.shopId(), system);
            return n == null ? 0 : n.intValue();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private long auditCount(String action) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " errs_audit_events WHERE shop_id = ? AND action = ?",
                    rs -> rs.getLong(1), h.shopId(), action);
            return n == null ? 0 : n;
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LocalDate today() { return TestEnv.dbToday(); }

    // ---- happy path ---------------------------------------------------------

    @Test
    void qbExportWritesBalancedIifAndMarksWos() throws Exception {
        seedQbAccounts();
        Completion comp = completedWo("QBX-1", "100.00", "50.00",
                "0.0825", false);

        InterchangeExportService.ExportOutcome out = exports.export(
                InterchangeExportService.QB, today().minusDays(1),
                today(), true, true, 7L);

        assertEquals(1, out.exported());
        assertEquals(0, out.skippedWithoutJournal());
        Path file = tempDir.resolve(out.fileName());
        assertTrue(Files.isRegularFile(file), "IIF file must exist");
        String body = Files.readString(file);
        assertTrue(body.startsWith("!TRNS\tTRNSID\tTRNSTYPE\t"),
                "kb/07 TRNS header field map");
        assertTrue(body.contains("\r\n!SPL\tSPLID\tTRNSTYPE\t"),
                "kb/07 SPL header field map");
        assertTrue(body.contains("\r\n!ENDTRNS\r\n"), "!ENDTRNS");
        assertTrue(body.contains("GENERAL JOURNAL"), "txn type");
        assertTrue(body.contains("State Board of Equalization"),
                "legacy tax SPL line name");
        assertBalancedIif(body);
        // TRNS row: +WO total, DOCNUM = WO#, memo shape.
        assertTrue(body.contains("\t" + comp.totals().grandTotal()
                        .setScale(2, java.math.RoundingMode.HALF_UP)
                        .toPlainString() + "\t"),
                "TRNS amount must be the WO grand total");
        assertTrue(body.contains("\"QBX-1\""), "DOCNUM = WO number");
        assertTrue(body.contains("WO # QBX-1"), "legacy MEMO shape");

        assertEquals(1, markCount(InterchangeExportService.QB));
        try (Connection c = ds.getConnection()) {
            Map<String, Object> m = EngineDb.queryRow(c,
                    "SELECT * FROM export_marks WHERE shop_id = ?"
                    + " AND work_order_id = ? AND system_code = ?",
                    h.shopId(), comp.workOrderId(),
                    InterchangeExportService.QB);
            assertNotNull(m, "sent mark must be written");
            assertNotNull(m.get("exported_at"));
            assertEquals(7L, ((Number) m.get("exported_by")).longValue());
            assertNull(m.get("undone_at"));
        }
        assertEquals(1, auditCount("QB_EXPORT"));
    }

    // ---- selection filters ---------------------------------------------------

    @Test
    void markedWosAreExcludedUnlessIncludePreviouslySent() throws Exception {
        seedQbAccounts();
        completedWo("QBX-2", "100.00", null, null, true);
        exports.export(InterchangeExportService.QB, today(), today(),
                true, true, 7L);
        // Second plain run: the only WO is marked -> nothing to export.
        ErrsException.State e = assertThrows(ErrsException.State.class,
                () -> exports.export(InterchangeExportService.QB,
                        today(), today(), false, false, 7L));
        assertTrue(e.getMessage().contains("No work orders match"),
                "legacy empty-selection guard: " + e.getMessage());
        assertEquals(1, markCount(InterchangeExportService.QB),
                "no duplicate marks");
        assertEquals(1, auditCount("QB_EXPORT"), "no extra audit rows");

        // Include Previously Sent re-includes the marked WO (re-mark).
        InterchangeExportService.ExportOutcome out = exports.export(
                InterchangeExportService.QB, today(), today(), true,
                true, 7L);
        assertEquals(1, out.exported());
        assertEquals(1, markCount(InterchangeExportService.QB));
    }

    @Test
    void unpaidArWorkOrdersNeedTheCheckbox() throws Exception {
        seedQbAccounts();
        // A: fully paid -> always eligible. B: issued, unpaid -> only
        // with Include UnPaid AR (live WO 17948 rule).
        Completion a = completedWo("QBX-A", "100.00", null, null, true);
        Completion b = completedWo("QBX-B", "60.00", null, null, true,
                false);

        InterchangeExportService.ExportOutcome base = exports.export(
                InterchangeExportService.QB, today(), today(), false,
                false, 7L);
        assertEquals(1, base.exported(), "unpaid-AR WO must be excluded");
        String body = readOnly(tempDir, base.fileName());
        assertTrue(body.contains("\"QBX-A\""));
        assertFalse(body.contains("QBX-B"),
                "unpaid AR must not leak into the base export");

        InterchangeExportService.ExportOutcome both = exports.export(
                InterchangeExportService.QB, today(), today(), true,
                true, 7L);
        assertEquals(2, both.exported(), "checkbox adds the unpaid AR WO");
        assertEquals(2, markCount(InterchangeExportService.QB));
    }

    private static String readOnly(Path dir, String name) {
        try {
            return Files.readString(dir.resolve(name));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- undo -----------------------------------------------------------------

    @Test
    void undoClearsMarksWithAuditAndReexportWorks() throws Exception {
        seedQbAccounts();
        completedWo("QBX-3", "100.00", null, null, true);
        exports.export(InterchangeExportService.QB, today(), today(),
                true, true, 7L);
        assertEquals(1, markCount(InterchangeExportService.QB));

        int n = exports.undo(InterchangeExportService.QB, today(),
                today(), 8L);
        assertEquals(1, n);
        assertEquals(0, markCount(InterchangeExportService.QB));
        assertEquals(1, auditCount("QB_EXPORT_UNDO"));
        try (Connection c = ds.getConnection()) {
            Map<String, Object> m = EngineDb.queryRow(c,
                    "SELECT * FROM export_marks WHERE shop_id = ?"
                    + " AND system_code = ?", h.shopId(),
                    InterchangeExportService.QB);
            assertNotNull(m.get("undone_at"));
            assertEquals(8L, ((Number) m.get("undone_by")).longValue());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }

        // Re-export after undo (legacy SentToQB 0 -> 1 again) clears
        // the undone stamps.
        InterchangeExportService.ExportOutcome out = exports.export(
                InterchangeExportService.QB, today(), today(), true,
                true, 9L);
        assertEquals(1, out.exported());
        try (Connection c = ds.getConnection()) {
            Map<String, Object> m = EngineDb.queryRow(c,
                    "SELECT * FROM export_marks WHERE shop_id = ?"
                    + " AND system_code = ?", h.shopId(),
                    InterchangeExportService.QB);
            assertNull(m.get("undone_at"), "re-mark clears the undo");
            assertEquals(9L, ((Number) m.get("exported_by")).longValue());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void undoOutsideRangeIsALegalNoop() throws Exception {
        seedQbAccounts();
        completedWo("QBX-4", "100.00", null, null, true);
        exports.export(InterchangeExportService.QB, today(), today(),
                true, true, 7L);
        int n = exports.undo(InterchangeExportService.QB,
                today().minusDays(30), today().minusDays(15), 7L);
        assertEquals(0, n, "legacy undo with an empty range was a "
                + "zero-write confirmation");
        assertEquals(1, markCount(InterchangeExportService.QB));
    }

    // ---- fail-closed guards ----------------------------------------------------

    @Test
    void missingQbAccountMappingsFailClosed() throws Exception {
        completedWo("QBX-5", "100.00", null, null, true);
        ErrsException.Validation e = assertThrows(
                ErrsException.Validation.class,
                () -> exports.export(InterchangeExportService.QB,
                        today(), today(), true, true, 7L));
        assertTrue(e.getMessage().contains("must first setup the QB"),
                "legacy guard message: " + e.getMessage());
        assertEquals(0, markCount(InterchangeExportService.QB));
        try (var files = Files.list(tempDir)) {
            assertEquals(0, files.count(), "no file on a failed export");
        } catch (IOException e2) {
            throw new IllegalStateException(e2);
        }
    }

    @Test
    void invertedDateRangeIsRejected() throws Exception {
        assertThrows(ErrsException.Validation.class,
                () -> exports.export(InterchangeExportService.QB,
                        today(), today().minusDays(1), false, false, 7L));
    }

    @Test
    void wosWithoutJournalAreSkippedAndCounted() throws Exception {
        seedQbAccounts();
        Completion keep = completedWo("QBX-6", "100.00", null, null, true);
        Completion drop = completedWo("QBX-7", "80.00", null, null, true);
        // Simulate imported history: finished WO whose close journal
        // was never posted (kb/13: no imported AR/AP/GL).
        env.engine().runTx(c -> {
            EngineDb.exec(c, "DELETE FROM journal_lines WHERE"
                    + " journal_entry_id = ?", drop.journalEntryId());
            EngineDb.exec(c, "DELETE FROM journal_entries WHERE"
                    + " journal_entry_id = ?", drop.journalEntryId());
        });

        InterchangeExportService.ExportOutcome out = exports.export(
                InterchangeExportService.QB, today(), today(), true,
                true, 7L);
        assertEquals(1, out.exported());
        assertEquals(1, out.skippedWithoutJournal(),
                "skips must be counted, never fabricated");
        assertEquals(1, markCount(InterchangeExportService.QB));
    }

    // ---- shop isolation ---------------------------------------------------------

    @Test
    void exportNeverTouchesOtherShops() throws Exception {
        seedQbAccounts();
        completedWo("QBX-8", "100.00", null, null, true);
        TestEnv.Env other = TestEnv.newEnv();
        extraEnvs.add(other);
        other.engine().accounts();
        long otherWo = other.engine().workOrders().createWo("QBX-8-OTHER",
                other.handles().customerId(), null, null, null, true,
                "diag", null);
        other.engine().workOrders().addLabor(otherWo, "l", d("1"),
                d("100"), true, null, null, true);
        other.engine().workOrders().complete(otherWo, true, "CREDIT", "13");

        InterchangeExportService.ExportOutcome out = exports.export(
                InterchangeExportService.QB, today(), today(), true,
                true, 7L);
        assertEquals(1, out.exported(), "only this shop's WO exports");

        try (Connection c = TestEnv.dataSource().getConnection()) {
            Long n = EngineDb.querySingle(c, "SELECT COUNT(*) FROM"
                    + " export_marks WHERE shop_id = ?",
                    rs -> rs.getLong(1), other.handles().shopId());
            assertEquals(0, n == null ? 0 : n,
                    "other shop must carry no marks");
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- sent listing + download safety ------------------------------------------

    @Test
    void sentRowsMirrorMarksWithEngineGroupTotals() throws Exception {
        seedQbAccounts();
        completedWo("QBX-9", "100.00", "50.00", null, true);
        exports.export(InterchangeExportService.QB, today(), today(),
                true, true, 7L);
        List<InterchangeExportService.SentRow> rows =
                exports.sentRows(InterchangeExportService.QB);
        assertEquals(1, rows.size());
        InterchangeExportService.SentRow r = rows.getFirst();
        assertEquals("QBX-9", r.woNumber());
        assertEquals(0, d("100.00").compareTo(r.laborSell()));
        assertEquals(0, d("50.00").compareTo(r.partsSell()));
        assertEquals(0, d("150.00").compareTo(r.total()));
        assertEquals(0, exports.sentRows(InterchangeExportService.PEACH)
                .size(), "peach listing must stay empty");
    }

    @Test
    void downloadRejectsTraversalAndMissingFiles() throws Exception {
        assertThrows(ErrsException.Validation.class,
                () -> exports.exportFile("../../etc/passwd"));
        assertThrows(ErrsException.Validation.class,
                () -> exports.exportFile("..\\..\\windows\\win.ini"));
        assertThrows(ErrsException.Validation.class,
                () -> exports.exportFile("QBExport-2026.iif/../../x"));
        assertThrows(ErrsException.NotFound.class,
                () -> exports.exportFile("QBExport-19990101-000000.iif"));
    }

    // ---- peachtree -----------------------------------------------------------------

    @Test
    void peachExportWritesTsvAndMarksPeach() throws Exception {
        completedWo("PCH-1", "100.00", "50.00", null, true);
        InterchangeExportService.ExportOutcome out = exports.export(
                InterchangeExportService.PEACH, today(), today(), true,
                true, 7L);
        assertEquals(1, out.exported());
        assertTrue(out.fileName().startsWith("PeachExport-"));
        assertTrue(out.fileName().endsWith(".txt"));
        String body = readOnly(tempDir, out.fileName());
        List<String> lines = new ArrayList<>(List.of(
                body.split("\r\n")));
        assertEquals("WorkorderID\tDateFinished\tCustomer\tLaborSell"
                + "\tPartsSell\tSubletSell\tSSSell\tTotal", lines.get(0));
        assertEquals(2, lines.size(), "header + one row");
        assertTrue(lines.get(1).startsWith("PCH-1\t"), "row keyed by WO");
        assertTrue(lines.get(1).contains("\t100.00\t50.00\t"),
                "group totals from the engine journal");

        assertEquals(1, markCount(InterchangeExportService.PEACH));
        assertEquals(0, markCount(InterchangeExportService.QB),
                "peach marks must not touch the QB flag");
        assertEquals(1, auditCount("PEACH_EXPORT"));
        List<InterchangeExportService.SentRow> sent =
                exports.sentRows(InterchangeExportService.PEACH);
        assertEquals(1, sent.size());
        assertEquals("PCH-1", sent.getFirst().woNumber());
    }

    @Test
    void unknownSystemIsRejected() throws Exception {
        assertThrows(ErrsException.Validation.class,
                () -> exports.export("quickbooks", today(), today(),
                        false, false, 7L));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
    }
}

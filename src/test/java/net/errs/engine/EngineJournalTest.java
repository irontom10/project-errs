package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.gl.JournalPoster.Line;
import net.errs.engine.gl.JournalPoster.Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 reliability: journal invariants (unbalanced/zero/negative lines
 * impossible), entry-number uniqueness under concurrent posting, reversal
 * linkage and double-reversal guard.
 */
class EngineJournalTest {

    private Env env;
    private ErrsEngine engine;
    private long checking;
    private long ar;

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        engine = env.engine();
        engine.accounts();
        checking = engine.readTx(c ->
                engine.accounts().accountForCode("1000"));
        ar = engine.readTx(c ->
                engine.accounts().accountForCode("1040"));
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    @Test
    void unbalancedEntryRejected() {
        assertThrows(ErrsException.Invariant.class, () ->
                engine.runTx(c -> engine.journal().post(c, new Request(
                        LocalDate.now(), "test", "UNBAL-1", "unbalanced",
                        List.of(Line.dr(checking, d("10.00"), "x"),
                                Line.cr(ar, d("9.99"), "y"))))));
        // nothing persisted
        Long n = TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM journal_entries WHERE source_reference = ?",
                "UNBAL-1");
        assertEquals(0, n);
    }

    @Test
    void zeroAmountLineRejected() {
        assertThrows(ErrsException.Invariant.class, () ->
                engine.runTx(c -> engine.journal().post(c, new Request(
                        LocalDate.now(), "test", "ZERO-1", "zero line",
                        List.of(Line.dr(checking, d("10.00"), "x"),
                                Line.cr(ar, BigDecimal.ZERO, "y"),
                                Line.cr(ar, d("10.00"), "z"))))));
    }

    @Test
    void bothSidesOneLineRejected() {
        assertThrows(ErrsException.Invariant.class, () ->
                engine.runTx(c -> engine.journal().post(c, new Request(
                        LocalDate.now(), "test", "BOTH-1", "both sides",
                        List.of(new Line(checking, d("5.00"), d("5.00"), "x"),
                                Line.cr(ar, d("5.00"), "y"))))));
    }

    @Test
    void singleLineEntryRejected() {
        assertThrows(ErrsException.Validation.class, () ->
                engine.runTx(c -> engine.journal().post(c, new Request(
                        LocalDate.now(), "test", "ONE-1", "one line",
                        List.of(Line.dr(checking, d("1.00"), "x"))))));
    }

    @Test
    void replaySameSourceReferenceRejected() {
        engine.runTx(c -> engine.journal().post(c, new Request(
                LocalDate.now(), "test", "IDEM-1", "first",
                List.of(Line.dr(checking, d("1.00"), "x"),
                        Line.cr(ar, d("1.00"), "y")))));
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.runTx(c -> engine.journal().post(c, new Request(
                        LocalDate.now(), "test", "IDEM-1", "replay",
                        List.of(Line.dr(checking, d("1.00"), "x"),
                                Line.cr(ar, d("1.00"), "y"))))));
    }

    @Test
    void concurrentPostersNeverCollideOnEntryNumber() throws Exception {
        int threads = 6;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> failures = new java.util.concurrent.CopyOnWriteArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    engine.runTx(c -> engine.journal().post(c, new Request(
                            LocalDate.now(), "test", "CONC-" + n,
                            "concurrent",
                            List.of(Line.dr(checking, d("1.00"), "x"),
                                    Line.cr(ar, d("1.00"), "y")))));
                } catch (Throwable e) {
                    failures.add(e);
                } finally {
                    done.countDown();
                }
            });
            t.start();
        }
        start.countDown();
        assertTrue(done.await(60, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(failures.isEmpty(), "concurrent failures: " + failures);
        // all entry numbers unique across the whole table (shop-scoped)
        Long dupes = TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) - COUNT(DISTINCT entry_number)"
                + " FROM journal_entries WHERE shop_id = ?",
                env.handles().shopId());
        assertEquals(0, dupes);
    }

    @Test
    void reversalLinksAndDoubleReversalGuarded() {
        long entryId = engine.readTx(c -> engine.journal().post(c, new Request(
                LocalDate.now(), "test", "REV-1", "original",
                List.of(Line.dr(checking, d("25.00"), "x"),
                        Line.cr(ar, d("25.00"), "y")))));
        long revId = engine.readTx(c ->
                engine.journal().reverse(c, entryId, LocalDate.now(), "test rev"));
        engine.runTx(c -> {
            // original untouched, reversal flipped
            var orig = EngineDb.queryRow(c,
                    "SELECT debit, credit FROM journal_lines WHERE"
                    + " journal_entry_id = ? ORDER BY line_number LIMIT 1",
                    entryId);
            assertEquals(0, d("25.00").compareTo((BigDecimal) orig.get("debit")));
            var rev = EngineDb.queryRow(c,
                    "SELECT debit, credit FROM journal_lines WHERE"
                    + " journal_entry_id = ? ORDER BY line_number LIMIT 1",
                    revId);
            assertEquals(0, d("25.00").compareTo((BigDecimal) rev.get("credit")));
            Long link = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries WHERE"
                    + " reverses_journal_entry_id = ?",
                    rs -> rs.getLong(1), entryId);
            assertEquals(1, link);
        });
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.runTx(c -> engine.journal().reverse(c, entryId,
                        LocalDate.now(), "again")));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}

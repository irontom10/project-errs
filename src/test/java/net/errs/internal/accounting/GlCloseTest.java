package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Period Close (legacy frmGLyGeneralLedgerCloseDialog): one balanced
 *  gl_close entry zeroing revenue/expense activity into the equity
 *  account. Fixture period 2001-02 — the Autos2000 GL carry-over spans
 *  2001–2024 but 2001-02/03/04 carry no ambient entries, so the fixture
 *  periods stay isolated (QA/test activity is 2026+ only).
 *  Journal rows/entries and fixture accounts are deleted in finally
 *  blocks — the shared disposable DB persists across runs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class GlCloseTest {

    private static final LocalDate FROM = LocalDate.of(2001, 2, 1);
    private static final LocalDate TO = LocalDate.of(2001, 2, 28);
    private static final LocalDate ACTIVITY = LocalDate.of(2001, 2, 15);
    private static final LocalDate EMPTY_FROM = LocalDate.of(2001, 4, 1);
    private static final LocalDate EMPTY_TO = LocalDate.of(2001, 4, 30);

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;
    @Autowired
    EngineHolder engines;
    @Autowired
    DataSource ds;

    private final List<Long> entries = new ArrayList<>();
    private final List<Long> accounts = new ArrayList<>();

    private long fixtureAccount(String run, String type) throws Exception {
        long id = accounting.saveAccount(null, "CLZ" + run + type,
                "close fixture " + run + type, type, null, true);
        accounts.add(id);
        return id;
    }

    private void cleanup() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (long e : entries) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM journal_lines WHERE journal_entry_id = ?")) {
                    ps.setLong(1, e);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM journal_entries WHERE journal_entry_id = ?")) {
                    ps.setLong(1, e);
                    ps.executeUpdate();
                }
            }
            for (long id : accounts) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM ledger_accounts WHERE ledger_account_id = ?")) {
                    ps.setLong(1, id);
                    ps.executeUpdate();
                }
            }
        }
        entries.clear();
        accounts.clear();
        engines.invalidate();
    }

    /** Balanced seed inside the fixture period: Dr asset 300 +
     *  Dr expense 100 = Cr revenue 400 (net income 300). */
    private void seedActivity(String run, long asset, long exp, long rev)
            throws Exception {
        String reason = "close fixture " + run;
        long id = accounting.postAdjustment(ACTIVITY, reason, List.of(
                new AccountingService.AdjustmentLine(asset,
                        new BigDecimal("300.00"), true, reason),
                new AccountingService.AdjustmentLine(exp,
                        new BigDecimal("100.00"), true, reason),
                new AccountingService.AdjustmentLine(rev,
                        new BigDecimal("400.00"), false, reason)));
        entries.add(id);
    }

    private BigDecimal balanceOf(long accountId) {
        return accounting.chart().stream()
                .filter(m -> accountId == ((Number) m.get("id")).longValue())
                .map(m -> (BigDecimal) m.get("balance"))
                .findFirst().orElseThrow();
    }

    @Test
    void closeZeroesRevenueExpenseIntoEquity() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long rev = fixtureAccount(run, "revenue");
            long exp = fixtureAccount(run, "expense");
            long eq = fixtureAccount(run, "equity");
            long asset = fixtureAccount(run, "asset");
            seedActivity(run, asset, exp, rev);
            long id = accounting.closePeriod(FROM, TO, eq);
            entries.add(id);
            assertNotNull(id);
            Map<String, Object> entry = accounting.glEntry(id);
            assertEquals("gl_close", entry.get("kind"));
            assertEquals("posted", entry.get("status"));
            assertEquals("CLOSE-" + FROM + "-" + TO, entry.get("ref"));
            assertEquals(TO.toString(), entry.get("date"));
            // Lines: Dr revenue 400, Cr expense 100, Cr equity 300.
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> lines =
                    (List<Map<String, Object>>) entry.get("lines");
            assertEquals(3, lines.size());
            Map<String, BigDecimal> dr = new java.util.HashMap<>();
            Map<String, BigDecimal> cr = new java.util.HashMap<>();
            for (var l : lines) {
                String code = (String) l.get("code");
                dr.put(code, (BigDecimal) l.get("debit"));
                cr.put(code, (BigDecimal) l.get("credit"));
            }
            assertEquals(0, new BigDecimal("400.00")
                    .compareTo(dr.get("CLZ" + run + "revenue")));
            assertEquals(0, BigDecimal.ZERO.compareTo(
                    cr.get("CLZ" + run + "revenue")));
            assertEquals(0, new BigDecimal("100.00")
                    .compareTo(cr.get("CLZ" + run + "expense")));
            assertEquals(0, new BigDecimal("300.00")
                    .compareTo(cr.get("CLZ" + run + "equity")));
            // Derived balances: revenue and expense back to zero,
            // equity carries the 300 net income as a credit balance.
            assertEquals(0, BigDecimal.ZERO.compareTo(balanceOf(rev)),
                    "revenue balance after close");
            assertEquals(0, BigDecimal.ZERO.compareTo(balanceOf(exp)),
                    "expense balance after close");
            assertEquals(0, new BigDecimal("-300.00")
                    .compareTo(balanceOf(eq)), "equity balance after close");
            // The close does not touch assets: the seed's Dr 300 stands.
            assertEquals(0, new BigDecimal("300.00")
                    .compareTo(balanceOf(asset)), "asset balance after close");
        } finally {
            cleanup();
        }
    }

    @Test
    void secondCloseOfSamePeriodIsDuplicate() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long rev = fixtureAccount(run, "revenue");
            long exp = fixtureAccount(run, "expense");
            long eq = fixtureAccount(run, "equity");
            long asset = fixtureAccount(run, "asset");
            seedActivity(run, asset, exp, rev);
            long id = accounting.closePeriod(FROM, TO, eq);
            entries.add(id);
            // New activity posted into the already-closed period: the
            // close is idempotent per period (CLOSE-<from>-<to>), so a
            // second close raises Duplicate rather than double-posting.
            seedActivity(run, asset, exp, rev);
            ErrsException.Duplicate d = assertThrows(
                    ErrsException.Duplicate.class,
                    () -> accounting.closePeriod(FROM, TO, eq));
            assertTrue(d.getMessage().toLowerCase().contains("close")
                    || d.getMessage().toLowerCase().contains("duplicate")
                    || d.getMessage().toLowerCase().contains("exist"),
                    d.getMessage());
        } finally {
            cleanup();
        }
    }

    @Test
    void validationRejectsBadClose() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long rev = fixtureAccount(run, "revenue");
            long exp = fixtureAccount(run, "expense");
            long eq = fixtureAccount(run, "equity");
            long asset = fixtureAccount(run, "asset");
            seedActivity(run, asset, exp, rev);
            int afterSeed = entries.size();
            // Non-equity account -> Validation.
            ErrsException.Validation wrongType = assertThrows(
                    ErrsException.Validation.class,
                    () -> accounting.closePeriod(FROM, TO, rev));
            assertTrue(wrongType.getMessage()
                    .contains("not an equity account"),
                    wrongType.getMessage());
            // Unknown account -> Validation.
            assertThrows(ErrsException.Validation.class,
                    () -> accounting.closePeriod(FROM, TO, 999999999L));
            // Empty period -> Validation (nothing posted).
            ErrsException.Validation empty = assertThrows(
                    ErrsException.Validation.class,
                    () -> accounting.closePeriod(EMPTY_FROM, EMPTY_TO, eq));
            assertTrue(empty.getMessage()
                    .contains("no revenue or expense activity"),
                    empty.getMessage());
            // from after to -> Validation.
            assertThrows(ErrsException.Validation.class,
                    () -> accounting.closePeriod(TO, FROM, eq));
            // Nothing was posted by any rejected attempt.
            assertEquals(afterSeed, entries.size());
        } finally {
            cleanup();
        }
    }

    @Test
    void apiAndPageSurfaces() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long rev = fixtureAccount(run, "revenue");
            long exp = fixtureAccount(run, "expense");
            long eq = fixtureAccount(run, "equity");
            long asset = fixtureAccount(run, "asset");
            seedActivity(run, asset, exp, rev);
            // Page form surface -> redirect to the new entry detail.
            String location = mvc.perform(post("/accounting/close")
                            .param("from", FROM.toString())
                            .param("to", TO.toString())
                            .param("equityAccount", String.valueOf(eq)))
                    .andExpect(status().is3xxRedirection())
                    .andReturn().getResponse().getRedirectedUrl();
            assertNotNull(location);
            long pageId = Long.parseLong(location.replaceAll(
                    ".*/accounting/gl/(\\d+).*", "$1"));
            entries.add(pageId);
            assertEquals("gl_close",
                    accounting.glEntry(pageId).get("kind"));
            // API surface for a NEW period (the fixture period is now
            // closed): 200 + id.
            String body = "{\"from\":\"2001-03-01\",\"to\":\"2001-03-31\","
                    + "\"equityAccountId\":" + eq + "}";
            mvc.perform(post("/api/v1/accounting/close")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
            // Duplicate close of the closed period via API -> 409
            // (new activity in the period so the close is not a no-op).
            seedActivity(run, asset, exp, rev);
            String dup = "{\"from\":\"" + FROM + "\",\"to\":\"" + TO
                    + "\",\"equityAccountId\":" + eq + "}";
            mvc.perform(post("/api/v1/accounting/close")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(dup))
                    .andExpect(status().isConflict());
        } finally {
            cleanup();
        }
    }
}

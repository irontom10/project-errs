package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** GL Adjustments (legacy frmGLzGLAdjustments): balanced manual entries
 *  through the engine JournalPoster. Covers the service, the page form
 *  (parallel acct/debit/credit/desc lists) and the API surface, plus
 *  validation (balance, amounts, foreign-shop accounts, line count).
 *  Journal rows/entries and fixture accounts are deleted in finally
 *  blocks — the shared disposable DB persists across runs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class GlAdjustmentTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;
    @Autowired
    DataSource ds;

    private final List<Long> entries = new ArrayList<>();
    private final List<Long> accounts = new ArrayList<>();

    /** One ledger account of a planted foreign shop: TestEnv.newEnv
     *  seeds every new shop with a full chart, so the foreign-shop
     *  guard never reads ambient data (fx-fix-scoping-tests). */
    private long accountOf(long shopId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT ledger_account_id FROM ledger_accounts"
                     + " WHERE shop_id = ? ORDER BY ledger_account_id"
                     + " LIMIT 1")) {
            ps.setLong(1, shopId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the planted foreign shop has accounts");
                return rs.getLong(1);
            }
        }
    }

    private long fixtureAccount(String run, String type) throws Exception {
        long id = accounting.saveAccount(null, "ADJ" + run + type,
                "adjustment fixture " + run + type, type, null, true);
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
    }

    private List<AccountingService.AdjustmentLine> balanced(
            long drAcct, long crAcct, String amount, String reason) {
        BigDecimal amt = new BigDecimal(amount);
        return List.of(
                new AccountingService.AdjustmentLine(drAcct, amt, true,
                        reason),
                new AccountingService.AdjustmentLine(crAcct, amt, false,
                        reason));
    }

    @Test
    void balancedAdjustmentPostsAndFlowsToGl() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long dr = fixtureAccount(run, "asset");
            long cr = fixtureAccount(run, "expense");
            String reason = "adjustment fixture " + run;
            long id = accounting.postAdjustment(LocalDate.now(), reason,
                    balanced(dr, cr, "123.45", reason));
            entries.add(id);
            assertNotNull(id);
            // The entry is posted, tagged gl_adjustment, described.
            Map<String, Object> entry = accounting.glEntry(id);
            assertEquals("gl_adjustment", entry.get("kind"));
            assertEquals("posted", entry.get("status"));
            assertEquals(reason, entry.get("desc"));
            assertTrue(String.valueOf(entry.get("ref"))
                    .startsWith("ADJ-"), String.valueOf(entry.get("ref")));
            // Two lines: one debit, one credit, equal amounts.
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> lines =
                    (List<Map<String, Object>>) entry.get("lines");
            assertEquals(2, lines.size());
            assertEquals(0, new BigDecimal("123.45")
                    .compareTo((BigDecimal) lines.get(0).get("debit")));
            assertEquals(0, BigDecimal.ZERO.compareTo(
                    (BigDecimal) lines.get(0).get("credit")));
            assertEquals(0, new BigDecimal("123.45")
                    .compareTo((BigDecimal) lines.get(1).get("credit")));
            // It shows in the GL list for today.
            String today = LocalDate.now().toString();
            boolean listed = accounting
                    .glEntries(today, today, null).stream()
                    .anyMatch(m -> id == ((Number) m.get("id")).longValue());
            assertTrue(listed, "the adjustment must appear in the GL list");
        } finally {
            cleanup();
        }
    }

    @Test
    void validationRejectsBadEntries() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long dr = fixtureAccount(run, "asset");
            long cr = fixtureAccount(run, "expense");
            String reason = "validation fixture " + run;
            // Unbalanced (Dr != Cr) -> 400 Validation.
            List<AccountingService.AdjustmentLine> unbalanced = List.of(
                    new AccountingService.AdjustmentLine(dr,
                            new BigDecimal("100.00"), true, reason),
                    new AccountingService.AdjustmentLine(cr,
                            new BigDecimal("50.00"), false, reason));
            ErrsException.Validation ub = assertThrows(
                    ErrsException.Validation.class,
                    () -> accounting.postAdjustment(LocalDate.now(),
                            reason, unbalanced));
            assertTrue(ub.getMessage().contains("unbalanced"),
                    ub.getMessage());
            // Zero / negative amount -> Validation.
            assertThrows(ErrsException.Validation.class,
                    () -> accounting.postAdjustment(LocalDate.now(), reason,
                            List.of(
                                    new AccountingService.AdjustmentLine(
                                            dr, BigDecimal.ZERO, true,
                                            reason),
                                    new AccountingService.AdjustmentLine(
                                            cr, BigDecimal.ZERO, false,
                                            reason))));
            assertThrows(ErrsException.Validation.class,
                    () -> accounting.postAdjustment(LocalDate.now(), reason,
                            List.of(
                                    new AccountingService.AdjustmentLine(
                                            dr, new BigDecimal("-5"), true,
                                            reason),
                                    new AccountingService.AdjustmentLine(
                                            cr, new BigDecimal("-5"),
                                            false, reason))));
            // Fewer than two lines -> Validation.
            assertThrows(ErrsException.Validation.class,
                    () -> accounting.postAdjustment(LocalDate.now(), reason,
                            List.of(new AccountingService.AdjustmentLine(
                                    dr, new BigDecimal("10"), true,
                                    reason))));
            // Blank reason -> Validation.
            assertThrows(ErrsException.Validation.class,
                    () -> accounting.postAdjustment(LocalDate.now(), "  ",
                            balanced(dr, cr, "10", reason)));
            // Nothing was posted by any rejected attempt.
            assertEquals(0, entries.size());
        } finally {
            cleanup();
        }
    }

    @Test
    void foreignShopAccountRejected() throws Exception {
        String run = String.valueOf(System.nanoTime());
        // The foreign account is PLANTED by the test (random shop id
        // + seeded chart), never read from ambient data.
        TestEnv.Env foreign = TestEnv.newEnv();
        try {
            long dr = fixtureAccount(run, "asset");
            long foreignAccount = accountOf(foreign.handles().shopId());
            String reason = "foreign fixture " + run;
            ErrsException.Validation v = assertThrows(
                    ErrsException.Validation.class,
                    () -> accounting.postAdjustment(LocalDate.now(), reason,
                            List.of(
                                    new AccountingService.AdjustmentLine(
                                            dr, new BigDecimal("10"), true,
                                            reason),
                                    new AccountingService.AdjustmentLine(
                                            foreignAccount,
                                            new BigDecimal("10"),
                                            false, reason))));
            assertTrue(v.getMessage().contains("not in the served shop"),
                    v.getMessage());
        } finally {
            TestEnv.closeAll(foreign);
            cleanup();
        }
    }

    @Test
    void apiPostsBalancedAdjustment() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long dr = fixtureAccount(run, "asset");
            long cr = fixtureAccount(run, "expense");
            String reason = "api adjustment " + run;
            String body = "{\"date\":\"" + LocalDate.now()
                    + "\",\"reason\":\"" + reason
                    + "\",\"lines\":["
                    + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                    + "\"debit\":true},"
                    + "{\"accountId\":" + cr + ",\"amount\":\"10.00\","
                    + "\"debit\":false}]}";
            String json = mvc.perform(post("/api/v1/accounting/adjustments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").exists())
                    .andReturn().getResponse().getContentAsString();
            long id = Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*",
                    "$1"));
            entries.add(id);
            assertEquals("gl_adjustment", accounting.glEntry(id).get("kind"));
            // Unbalanced via API -> 400.
            String bad = "{\"date\":\"" + LocalDate.now()
                    + "\",\"reason\":\"" + reason
                    + "\",\"lines\":["
                    + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                    + "\"debit\":true},"
                    + "{\"accountId\":" + cr + ",\"amount\":\"9.00\","
                    + "\"debit\":false}]}";
            mvc.perform(post("/api/v1/accounting/adjustments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(bad))
                    .andExpect(status().isBadRequest());
        } finally {
            cleanup();
        }
    }

    @Test
    void pageFormPostsBalancedAdjustment() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long dr = fixtureAccount(run, "asset");
            long cr = fixtureAccount(run, "expense");
            String reason = "form adjustment " + run;
            // Parallel lists: row 0 debit, row 1 credit, row 2 unused.
            String location = mvc.perform(post("/accounting/adjustments")
                            .param("date", LocalDate.now().toString())
                            .param("reason", reason)
                            .param("acct", String.valueOf(dr), "",
                                    String.valueOf(cr))
                            .param("debit", "42.50", "", "")
                            .param("credit", "", "", "42.50")
                            .param("desc", "", "", ""))
                    .andExpect(status().is3xxRedirection())
                    .andReturn().getResponse().getRedirectedUrl();
            assertNotNull(location);
            long id = Long.parseLong(location.replaceAll(".*gl/(\\d+).*",
                    "$1"));
            entries.add(id);
            Map<String, Object> entry = accounting.glEntry(id);
            assertEquals("gl_adjustment", entry.get("kind"));
            assertEquals(reason, entry.get("desc"));
            // A row with an amount but both sides -> 400.
            mvc.perform(post("/accounting/adjustments")
                            .param("date", LocalDate.now().toString())
                            .param("reason", reason)
                            .param("acct", String.valueOf(dr),
                                    String.valueOf(cr))
                            .param("debit", "10.00", "5.00")
                            .param("credit", "10.00", ""))
                    .andExpect(status().isBadRequest());
        } finally {
            cleanup();
        }
    }
}

package net.errs.internal.accounting;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineHolder;
import net.errs.engine.TestEnv;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** QA probe battery (fx-probe-accounting-writes): the accounting
 *  module's write surface — AR payments/refunds, GL adjustments,
 *  period close, chart maintenance, GL account setup — on both the
 *  API and the page/form routes, probed through the defect-class
 *  lens (references/defect-classes.md):
 *
 *  <ul>
 *   <li><b>F4 width caps</b> — DECIMAL(19,2) money overflow on the
 *       payment/adjustment edges (customer_payments.amount,
 *       customer_payment_allocations.amount and journal_lines
 *       debit/credit are all DECIMAL(19,2): 17 integer digits max);
 *       the adjustment reason (journal_entries.description is TEXT —
 *       counted BYTES under utf8mb4) and line descriptions
 *       (journal_lines.description VARCHAR(500) — counted CHARACTERS;
 *       a line without its own description mirrors the reason into
 *       it); chart code/name bounds (VARCHAR 40/200 characters).
 *       Every over-width input must be a labelled 400, never a MySQL
 *       1406/1264 surfacing as Invariant 500, and never a silent
 *       truncation. Exactly-at-width stays accepted (QA-3).</li>
 *   <li><b>F7 FK reference existence</b> — nonexistent customer on
 *       payment, nonexistent invoice allocation, foreign-customer
 *       invoice, nonexistent/inactive ledger account on adjustment,
 *       bad chart parent, garbage numeric ids. Existence failures
 *       must be Validation 400 (or the documented 409/404), never an
 *       FK-violation Invariant 500, and rejected writes must roll
 *       back whole.</li>
 *   <li><b>F9 garbage parse</b> — non-numeric amounts, garbage dates
 *       on adjustment/close. Labelled 400, never an uncaught parse
 *       exception 500.</li>
 *   <li><b>State guards</b> — missing/over/under allocation,
 *       allocation over the invoice ceiling, duplicate invoice within
 *       one payment, refund (engine unsupported => documented 409
 *       State on both surfaces), close period guards (empty/future
 *       period, inactive equity, garbage dates).</li>
 *  </ul>
 *
 * <p>Already-covered surface is cited, not re-probed: reference 112
 * cap + malformed payment fields + refund-without-amount + page-form
 * null-allocation handling (ArBoundaryValidationTest,
 * ArPaymentFormTest), adjustment balance/zero/negative/line-count/
 * foreign-shop (GlAdjustmentTest), close re-close/non-equity/unknown/
 * empty-period-service/inverted + API/page duplicate (GlCloseTest),
 * chart blank/type/duplicate/parent-cycle/foreign/404-edit
 * (GlChartEditTest), setup unknown/inactive/blank + round-trip
 * (GlSetupTest), grids (ArGridTest, AgingGridTest, GlGridTest,
 * ChartGridTest, StatementsGridTest), payment-types CRUD
 * (fx-probe-system-utils).
 *
 * <p>Fixture hygiene: customers are planted via CustomerService and
 * removed with {@link TestEnv#deleteCustomerFixtures} (FK-safe,
 * id-scoped closure over WOs/invoices/payments/allocations and their
 * journal entries); ledger accounts and manually-posted journal
 * entries are tracked by id and deleted id-scoped in @AfterEach (the
 * GlAdjustmentTest/GlSetupTest pattern); the setup test re-posts the
 * original codes in finally and deletes only the pref keys it
 * created. Never a name sweep. The close guards use the 2099 window,
 * SQL-verified empty of posted revenue/expense activity (2026-12-18,
 * shop 363: 0 journal entries, 0 revenue/expense lines) before the
 * assertion runs.
 *
 * <p>Money is DECIMAL(19,2) everywhere on this surface: 17 integer
 * digits max (Money.fitWidth). The unique TEST tokens ("FXA-"/
 * nanoTime) and the shop-363 scoping follow the campaign's fixture
 * lessons.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class AccountingWriteProbeTest {

    private static final LocalDate FUTURE_FROM = LocalDate.of(2099, 1, 1);
    private static final LocalDate FUTURE_TO = LocalDate.of(2099, 12, 31);

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    DataSource ds;
    @Autowired
    AccountingService accounting;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;

    private final List<Long> plantedCustomers = new ArrayList<>();
    private final List<Long> plantedAccounts = new ArrayList<>();
    private final List<Long> plantedEntries = new ArrayList<>();

    @AfterEach
    void cleanup() throws Exception {
        // Customer-scoped closure (WOs, invoices, payments,
        // allocations and their journal entries) via the merged
        // hygiene API — FK-safe, id-scoped.
        TestEnv.deleteCustomerFixtures(ds, plantedCustomers.stream()
                .mapToLong(Long::longValue).toArray());
        plantedCustomers.clear();
        try (Connection c = ds.getConnection()) {
            for (long e : plantedEntries) {
                EngineDb.exec(c, "DELETE FROM journal_lines"
                        + " WHERE journal_entry_id = ?", e);
                EngineDb.exec(c, "DELETE FROM journal_entries"
                        + " WHERE journal_entry_id = ?", e);
            }
            plantedEntries.clear();
            for (long id : plantedAccounts) {
                EngineDb.exec(c, "DELETE FROM ledger_accounts"
                        + " WHERE parent_account_id = ?", id);
                EngineDb.exec(c, "DELETE FROM ledger_accounts"
                        + " WHERE ledger_account_id = ?", id);
            }
            plantedAccounts.clear();
        }
        engines.invalidate();
    }

    // ---- fixtures -------------------------------------------------

    /** Customer with one completed-to-AR WO; returns
     *  [customerId, invoiceId] with a 100.00 invoice
     *  (ArBoundaryValidationTest fixture pattern). */
    private Object[] openArInvoice(String tag) throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "FXA " + tag + " " + System.nanoTime()));
        plantedCustomers.add(cust);
        return new Object[] { cust, completeWo(cust, tag) };
    }

    /** Completes a WO for the customer with 2h x $50 labor (no tax);
     *  returns the issued invoice id from the complete response. */
    private long completeWo(long cust, String tag) throws Exception {
        MvcResult wo = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("customerId", String.valueOf(cust)))))
                .andExpect(status().isOk()).andReturn();
        long woId = Long.parseLong(wo.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        mvc.perform(post("/api/v1/workorders/" + woId + "/labor")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "fx probe labor " + tag,
                        "hours", "2", "rate", "50", "taxable", "false",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        MvcResult done = mvc.perform(post("/api/v1/workorders/" + woId
                + "/complete")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "method", "CREDIT", "terms", "13"))))
                .andExpect(status().isOk()).andReturn();
        return Long.parseLong(done.getResponse().getContentAsString()
                .replaceAll("^.*invoiceId\"?\\s*:\\s*\"?(\\d+).*$", "$1"));
    }

    private long fixtureAccount(String run, String type, boolean active) {
        long id = accounting.saveAccount(null, "FXA" + run + type,
                "fx probe account " + run + type, type, null, active);
        plantedAccounts.add(id);
        return id;
    }

    private String body(Object... kv) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return mapper.writeValueAsString(m);
    }

    private String ref(String tag) {
        return "FXA-" + tag + "-" + System.nanoTime();
    }

    private long countPayments(long cust) {
        return engines.engine().readTx(conn -> EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM customer_payments WHERE customer_id = ?",
                rs -> rs.getLong(1), cust));
    }

    /** Slot -> currently-effective code (the setup form's values). */
    private Map<String, String> currentSlots() {
        Map<String, String> m = new LinkedHashMap<>();
        for (var r : accounting.setupRows()) {
            m.put(r.slot(), r.code());
        }
        return m;
    }

    /** Setup form params carrying {@code codes}, with one slot
     *  overridden (overrideSlot == null => no override). */
    private org.springframework.util.MultiValueMap<String, String> setupForm(
            Map<String, String> codes, String overrideSlot,
            String overrideCode) {
        var f = new org.springframework.util.LinkedMultiValueMap<
                String, String>();
        for (var e : codes.entrySet()) {
            f.add("slot." + e.getKey(),
                    e.getKey().equals(overrideSlot)
                            ? overrideCode : e.getValue());
        }
        return f;
    }

    /** The shop's slot pref keys that already exist (so the setup
     *  round-trip can delete only the keys it created). */
    private Set<String> existingPrefKeys() {
        long shopId = engines.engine().config().shopId();
        Set<String> keys = new HashSet<>();
        try (Connection c = ds.getConnection()) {
            for (String slot : EngineHolder.slotDefaults().keySet()) {
                String k = EngineHolder.slotPrefKey(slot);
                Long n = EngineDb.querySingle(c,
                        "SELECT COUNT(*) FROM shop_preferences"
                        + " WHERE shop_id = ? AND pref_key = ?",
                        rs -> rs.getLong(1), shopId, k);
                if (n != null && n > 0) {
                    keys.add(k);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return keys;
    }

    // ---- happy paths (battery coverage) ----------------------------

    @Test
    void paymentHappyPathThenRefundIsDocumentedUnsupported()
            throws Exception {
        // Multi-payment fixture: ONE fully-allocated invoice per
        // payment (the engine's strict-mode contract).
        Object[] t = openArInvoice("happy");
        long cust = (Long) t[0];
        long inv1 = (Long) t[1];
        long inv2 = completeWo(cust, "happy2");

        for (long inv : new long[] { inv1, inv2 }) {
            mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                    .contentType("application/json")
                    .content(body("amount", "100.00",
                            "reference", ref("pay"),
                            "allocations", mapper.readValue(
                                    "[{\"invoiceId\":\"" + inv
                                    + "\",\"amount\":\"100.00\"}]",
                                    List.class))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.posted").isNumber());
        }
        BigDecimal balance = engines.engine().readTx(
                c -> engines.engine().ar().customerBalance(c, cust));
        assertEquals(0, balance.compareTo(BigDecimal.ZERO),
                "both invoices fully allocated => zero balance");

        // Refund: the engine does not implement refunds/credits
        // (kb/08 O7) — the documented contract is State 409 on every
        // surface, BEFORE any database write. "Refund on unallocated"
        // is the same 409: there is no refund path to guard.
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/refund")
                .contentType("application/json")
                .content(body("amount", "10.00", "reason",
                        "fx probe refund")))
                .andExpect(status().isConflict());
        mvc.perform(post("/accounting/ar/" + cust + "/refund")
                .param("amount", "10.00")
                .param("reason", "fx probe refund"))
                .andExpect(status().isConflict());
        assertEquals(2, countPayments(cust),
                "the refused refunds posted nothing");
    }

    @Test
    void adjustmentHappyPathPostsBalancedEntry() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        String reason = "fx probe adjustment " + run;
        String json = mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"" + reason + "\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"42.50\","
                        + "\"debit\":true,\"description\":\"fx dr\"},"
                        + "{\"accountId\":" + cr + ",\"amount\":\"42.50\","
                        + "\"debit\":false,\"description\":\"fx cr\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").exists())
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1"));
        plantedEntries.add(id);
        Map<String, Object> entry = accounting.glEntry(id);
        assertEquals("gl_adjustment", entry.get("kind"));
        assertEquals("posted", entry.get("status"));
        assertEquals(reason, entry.get("desc"));
    }

    @Test
    void chartCreateThenEditViaApi() throws Exception {
        String run = String.valueOf(System.nanoTime());
        String code = "FXAC" + run;
        String json = mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("code", code,
                        "name", "fx probe chart " + run,
                        "type", "expense")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").exists())
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1"));
        plantedAccounts.add(id);
        assertEquals("expense",
                accounting.accountForEdit(id).get("type"));
        // Edit: rename + deactivate in one save.
        mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("id", String.valueOf(id), "code", code,
                        "name", "fx probe renamed " + run,
                        "type", "expense", "active", false)))
                .andExpect(status().isOk());
        var edited = accounting.accountForEdit(id);
        assertEquals("fx probe renamed " + run, edited.get("name"));
        assertEquals(false, edited.get("active"));
    }

    @Test
    void setupSaveRoundTripAndRestore() throws Exception {
        // Mirrors the proven GlSetupTest pattern: capture the current
        // effective codes, override ONE slot with a fixture account,
        // verify the engine rebuild — then restore in finally by
        // re-posting the original codes and deleting only the pref
        // keys this test created (keys that existed before keep
        // their restored values).
        Map<String, String> before = currentSlots();
        Set<String> hadKeys = existingPrefKeys();
        String run = String.valueOf(System.nanoTime());
        fixtureAccount(run, "asset", true);
        String code = "FXA" + run + "asset";
        try {
            mvc.perform(post("/accounting/setup")
                            .params(setupForm(before, AccountMap.WO_TOTAL,
                                    code)))
                    .andExpect(status().is3xxRedirection());
            assertEquals(code, engines.engine().config().slots()
                    .get(AccountMap.WO_TOTAL));
        } finally {
            mvc.perform(post("/accounting/setup")
                            .params(setupForm(before, null, null)))
                    .andExpect(status().is3xxRedirection());
            assertEquals(before.get(AccountMap.WO_TOTAL),
                    engines.engine().config().slots()
                            .get(AccountMap.WO_TOTAL));
            long shopId = engines.engine().config().shopId();
            try (Connection c = ds.getConnection()) {
                for (String slot : EngineHolder.slotDefaults().keySet()) {
                    String k = EngineHolder.slotPrefKey(slot);
                    if (!hadKeys.contains(k)) {
                        EngineDb.exec(c, "DELETE FROM shop_preferences"
                                + " WHERE shop_id = ? AND pref_key = ?",
                                shopId, k);
                    }
                }
            }
            engines.invalidate();
        }
    }

    // ---- F4: money width caps (DECIMAL(19,2)) ----------------------

    @Test
    void apiPaymentOverflowAmountIs400Not500() throws Exception {
        Object[] t = openArInvoice("m1");
        long cust = (Long) t[0];
        long inv = (Long) t[1];
        // DECIMAL(19,2) holds 17 integer digits; 1e999 and an
        // 18-digit value overflow. Strict-mode allocations must sum
        // to the payment, so MATCHING overflow passes the engine's
        // sum check and reaches the insert unless the edge rejects
        // it first: labelled 400, never a MySQL 1264 Invariant 500.
        for (String big : new String[] { "1e999",
                "999999999999999999.99" }) {
            mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                    .contentType("application/json")
                    .content(body("amount", big, "reference", ref("m1"),
                            "allocations", mapper.readValue(
                                    "[{\"invoiceId\":\"" + inv
                                    + "\",\"amount\":\"" + big + "\"}]",
                                    List.class))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message",
                            containsString("amount")));
            assertEquals(0, countPayments(cust),
                    "the overflow payment posted nothing");
        }
    }

    @Test
    void pagePaymentOverflowAmountIs400Not500() throws Exception {
        Object[] t = openArInvoice("m2");
        mvc.perform(post("/accounting/ar/" + t[0] + "/payment")
                .param("amount", "1e999")
                .param("reference", ref("m2"))
                .param("invoiceId", String.valueOf(t[1]))
                .param("allocAmount", "1e999"))
                .andExpect(status().isBadRequest());
        assertEquals(0, countPayments((Long) t[0]));
    }

    @Test
    void apiAdjustmentOverflowAmountIs400Not500() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        // Balanced raw sums (Dr == Cr == 1e999) pass the service's
        // balance check and reach the journal insert: the line amount
        // must be width-checked first (journal_lines debit/credit are
        // DECIMAL(19,2)).
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"fx overflow\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"1e999\","
                        + "\"debit\":true},"
                        + "{\"accountId\":" + cr + ",\"amount\":\"1e999\","
                        + "\"debit\":false}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("amount")));
        assertEquals(0, plantedEntries.size(),
                "the rejected adjustment posted nothing");
    }

    @Test
    void pageAdjustmentOverflowAmountIs400Not500() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        mvc.perform(post("/accounting/adjustments")
                .param("date", LocalDate.now().toString())
                .param("reason", "fx page overflow")
                .param("acct", String.valueOf(dr), String.valueOf(cr))
                .param("debit", "1e999", "")
                .param("credit", "", "1e999"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void apiPaymentOverWidthMethodIs400() throws Exception {
        // customer_payments.payment_method is VARCHAR(30) in both
        // schemas; the engine edge caps it (QA F4 sweep — covered at
        // the source, pinned here for the accounting surface).
        // Exactly-at-width stays accepted; over-width is a 400.
        Object[] t = openArInvoice("m3");
        mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("m3"),
                        "method", "M".repeat(31),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + t[1]
                                + "\",\"amount\":\"100.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("method")));
        assertEquals(0, countPayments((Long) t[0]));
    }

    // ---- F4: adjustment memo / line description width ---------------

    @Test
    void apiAdjustmentReasonOverLineWidthIs400() throws Exception {
        // journal_lines.description is VARCHAR(500) (CHARACTERS); a
        // line without its own description mirrors the reason into
        // it. 501 characters must be a labelled 400, never a 1406
        // Invariant 500 from the line insert.
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"" + "R".repeat(501) + "\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                        + "\"debit\":true},"
                        + "{\"accountId\":" + cr + ",\"amount\":\"10.00\","
                        + "\"debit\":false}]}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void apiAdjustmentReasonOverTextBytesIs400() throws Exception {
        // journal_entries.description is TEXT: 65535 BYTES under
        // utf8mb4 (not characters). 21845 CJK chars = 65535 bytes +
        // 1 ASCII = 65536 bytes: over the TEXT width. Explicit line
        // descriptions keep the reason out of the VARCHAR(500) sink,
        // so this probe isolates the TEXT cap.
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        String reason = "\u6f22".repeat(21845) + "X";
        assertEquals(65536,
                reason.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        .length);
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"" + reason + "\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                        + "\"debit\":true,\"description\":\"fx dr\"},"
                        + "{\"accountId\":" + cr + ",\"amount\":\"10.00\","
                        + "\"debit\":false,\"description\":\"fx cr\"}]}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void apiAdjustmentReasonExactlyAt500CharsAccepted() throws Exception {
        // Exactly-at-width contract (QA-3): 500 characters fit both
        // sinks (VARCHAR(500) line description, TEXT entry
        // description) and must post.
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        String reason = "E".repeat(500);
        String json = mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"" + reason + "\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                        + "\"debit\":true},"
                        + "{\"accountId\":" + cr + ",\"amount\":\"10.00\","
                        + "\"debit\":false}]}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1"));
        plantedEntries.add(id);
        assertEquals(reason, accounting.glEntry(id).get("desc"));
    }

    @Test
    void apiAdjustmentLineDescriptionOverWidthIs400() throws Exception {
        // An explicit line description over VARCHAR(500) characters
        // is a labelled 400 on its own (short reason).
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"fx short reason\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                        + "\"debit\":true,\"description\":\""
                        + "D".repeat(501) + "\"},"
                        + "{\"accountId\":" + cr + ",\"amount\":\"10.00\","
                        + "\"debit\":false}]}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void pageAdjustmentLineDescriptionOverWidthIs400() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        mvc.perform(post("/accounting/adjustments")
                .param("date", LocalDate.now().toString())
                .param("reason", "fx page width")
                .param("acct", String.valueOf(dr), String.valueOf(cr))
                .param("debit", "10.00", "")
                .param("credit", "", "10.00")
                .param("desc", "D".repeat(501), "fx ok"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    // ---- F4: chart + setup width bounds -----------------------------

    @Test
    void chartCodeNameWidthBounds() throws Exception {
        // ledger_accounts.account_code VARCHAR(40) / name VARCHAR(200)
        // (CHARACTERS — the service's char caps match the schema):
        // exactly-at-width accepted, over-width 400.
        String run = String.valueOf(System.nanoTime());
        String code40 = "C".repeat(40 - run.length()) + run;
        assertEquals(40, code40.length());
        String json = mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("code", code40,
                        "name", "N".repeat(200), "type", "expense")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        plantedAccounts.add(
                Long.parseLong(json.replaceAll(".*\"id\":(\\d+).*", "$1")));
        // Over-width code -> 400.
        mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("code", "C".repeat(41),
                        "name", "x", "type", "expense")))
                .andExpect(status().isBadRequest());
        // Over-width name -> 400.
        mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("code", "FXAW" + run,
                        "name", "N".repeat(201), "type", "expense")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void setupOverWidthCodeIs400() throws Exception {
        // A setup code must exist in the shop's chart; an over-width
        // garbage code can never match, so the existence guard
        // answers 400 before any write (the save validates the full
        // slot set first — a partial save must not half-update the
        // account map).
        Map<String, String> before = currentSlots();
        mvc.perform(post("/accounting/setup")
                        .params(setupForm(before, AccountMap.WO_TOTAL,
                                "X".repeat(300))))
                .andExpect(status().isBadRequest());
        assertEquals(before.get(AccountMap.WO_TOTAL),
                engines.engine().config().slots().get(AccountMap.WO_TOTAL));
    }

    // ---- F7: FK reference existence ---------------------------------

    @Test
    void apiPaymentNonexistentCustomerIs400() throws Exception {
        Object[] t = openArInvoice("f1");
        mvc.perform(post("/api/v1/accounting/ar/999999999/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("f1"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + t[1]
                                + "\",\"amount\":\"100.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("customer")));
        assertEquals(0, countPayments((Long) t[0]),
                "nothing posted against the real customer either");
    }

    @Test
    void pagePaymentNonexistentCustomerIs400() throws Exception {
        Object[] t = openArInvoice("f2");
        mvc.perform(post("/accounting/ar/999999999/payment")
                .param("amount", "100.00")
                .param("reference", ref("f2"))
                .param("invoiceId", String.valueOf(t[1]))
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void apiPaymentNonexistentInvoiceIs400AndRollsBack() throws Exception {
        Object[] t = openArInvoice("f3");
        // The payment header inserts before the allocations; a
        // nonexistent invoice ref must roll the whole payment back
        // (CONVENTIONS §6: no partial commit).
        mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("f3"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"999999998\","
                                + "\"amount\":\"100.00\"}]", List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("invoice")));
        assertEquals(0, countPayments((Long) t[0]),
                "the rejected payment left no header row");
    }

    @Test
    void apiPaymentForeignCustomerInvoiceIs400() throws Exception {
        Object[] a = openArInvoice("f4a");
        Object[] b = openArInvoice("f4b");
        // Customer A paying against customer B's invoice: the engine
        // rejects the cross-customer allocation as Validation 400
        // (not an FK/state 500), and rolls the payment back.
        mvc.perform(post("/api/v1/accounting/ar/" + a[0] + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("f4"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + b[1]
                                + "\",\"amount\":\"100.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("customer")));
        assertEquals(0, countPayments((Long) a[0]));
        assertEquals(0, countPayments((Long) b[0]));
    }

    @Test
    void apiRefundGuardsAmountButNeverReachesDb() throws Exception {
        Object[] t = openArInvoice("f5");
        // Refunds are engine-unsupported (kb/08 O7): the engine
        // throws State 409 before any database access — a nonexistent
        // customer or an over-refunded invoice makes no difference.
        mvc.perform(post("/api/v1/accounting/ar/999999999/refund")
                .contentType("application/json")
                .content(body("amount", "10.00", "reason", "fx probe")))
                .andExpect(status().isConflict());
        // Garbage amount is still a boundary 400 (parsed first).
        mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/refund")
                .contentType("application/json")
                .content(body("amount", "abc")))
                .andExpect(status().isBadRequest());
        assertEquals(0, countPayments((Long) t[0]));
    }

    @Test
    void apiAdjustmentNonexistentAndInactiveAccountsAre400()
            throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long inactive = fixtureAccount(run, "equity", false);
        // Nonexistent account -> 400 "not in the served shop".
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"fx f7\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                        + "\"debit\":true},"
                        + "{\"accountId\":999999999,\"amount\":\"10.00\","
                        + "\"debit\":false}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("account")));
        // Inactive account -> 400 (the engine fails closed on
        // inactive slot accounts; the adjustment guard mirrors it).
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"" + LocalDate.now()
                        + "\",\"reason\":\"fx f7\","
                        + "\"lines\":["
                        + "{\"accountId\":" + dr + ",\"amount\":\"10.00\","
                        + "\"debit\":true},"
                        + "{\"accountId\":" + inactive
                        + ",\"amount\":\"10.00\",\"debit\":false}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("active")));
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void chartBadParentAndGarbageIdsAre400() throws Exception {
        String run = String.valueOf(System.nanoTime());
        // Nonexistent parent -> 400 (Validation, not FK 500).
        mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("code", "FXAP" + run, "name", "fx parent",
                        "type", "expense", "parentId", "999999999")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("parent")));
        // Garbage numeric ids -> labelled 400 on both surfaces.
        mvc.perform(post("/api/v1/accounting/chart")
                .contentType("application/json")
                .content(body("id", "abc", "code", "x", "name", "y",
                        "type", "expense")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/accounting/chart")
                .param("id", "abc")
                .param("code", "FXAP" + run)
                .param("name", "fx page garbage id")
                .param("type", "expense"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void statementNonexistentCustomerPinsCurrentBehavior()
            throws Exception {
        // SUSPECTED (FX-ACCOUNTING.md): a nonexistent customer reads
        // as a silent EMPTY 200 (customerName null, zero balance, no
        // rows) while sibling reads (glEntry, chartEdit) answer 404.
        // Not a crash and not a write surface — pinned as the current
        // contract here; the integrator decides 404-vs-empty.
        mvc.perform(get("/api/v1/accounting/statement/999999999"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("\"customerName\":null")));
        mvc.perform(get("/accounting/statement/999999999"))
                .andExpect(status().isOk());
        // The same read on a REAL customer carries the name.
        Object[] t = openArInvoice("f6");
        String json = mvc.perform(
                get("/api/v1/accounting/statement/" + t[0]))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(json.contains("FXA f6"), json);
        assertNull(accounting.arDetail(999999999L).get("customerName"));
    }

    @Test
    void garbageNumericPathIdsAre400Not500() throws Exception {
        // @PathVariable long type mismatches are client errors
        // (GlobalExceptionHandler -> 400), never 500.
        mvc.perform(get("/api/v1/accounting/ar/abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/accounting/gl/abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/accounting/statement/abc"))
                .andExpect(status().isBadRequest());
        // A well-formed but nonexistent huge id routes normally and
        // hits the engine's customer existence guard (400, not an
        // FK 500).
        mvc.perform(post("/api/v1/accounting/ar/9007199254740993/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("g2"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"999999998\","
                                + "\"amount\":\"100.00\"}]", List.class))))
                .andExpect(status().isBadRequest());
    }

    // ---- F9: garbage parse ------------------------------------------

    @Test
    void apiPaymentGarbageAmountsAre400() throws Exception {
        Object[] t = openArInvoice("g1");
        for (String bad : new String[] { "abc", "NaN", "", " 12,50" }) {
            mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/payments")
                    .contentType("application/json")
                    .content(body("amount", bad, "reference", ref("g1"),
                            "allocations", mapper.readValue(
                                    "[{\"invoiceId\":\"" + t[1]
                                    + "\",\"amount\":\"100.00\"}]",
                                    List.class))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message",
                            containsString("amount")));
        }
        assertEquals(0, countPayments((Long) t[0]));
    }

    @Test
    void apiAdjustmentGarbageAndMissingDateAre400() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        String lines = "\"lines\":[{\"accountId\":" + dr
                + ",\"amount\":\"10.00\",\"debit\":true},"
                + "{\"accountId\":" + cr
                + ",\"amount\":\"10.00\",\"debit\":false}]";
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"date\":\"not-a-date\",\"reason\":\"fx\","
                        + lines + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("date")));
        mvc.perform(post("/api/v1/accounting/adjustments")
                .contentType("application/json")
                .content("{\"reason\":\"fx\"," + lines + "}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void pageAdjustmentGarbageDateIs400() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long dr = fixtureAccount(run, "asset", true);
        long cr = fixtureAccount(run, "expense", true);
        mvc.perform(post("/accounting/adjustments")
                .param("date", "garbage")
                .param("reason", "fx page date")
                .param("acct", String.valueOf(dr), String.valueOf(cr))
                .param("debit", "10.00", "")
                .param("credit", "", "10.00"))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    @Test
    void closeGarbageDatesAre400() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long eq = fixtureAccount(run, "equity", true);
        mvc.perform(post("/api/v1/accounting/close")
                .contentType("application/json")
                .content(body("from", "abc", "to", "2099-12-31",
                        "equityAccountId", String.valueOf(eq))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("from")));
        mvc.perform(post("/api/v1/accounting/close")
                .contentType("application/json")
                .content(body("to", "2099-12-31",
                        "equityAccountId", String.valueOf(eq))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/accounting/close")
                .param("from", "garbage")
                .param("to", "2099-12-31")
                .param("equityAccount", String.valueOf(eq)))
                .andExpect(status().isBadRequest());
        assertEquals(0, plantedEntries.size());
    }

    // ---- state guards -------------------------------------------------

    @Test
    void apiPaymentMissingAllocationsIs400() throws Exception {
        Object[] t = openArInvoice("s1");
        // Empty allocation list: the engine requires >= 1 allocation
        // (strict mode; an unallocated "credit" payment is a 400).
        mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("s1"),
                        "allocations", List.of())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("allocation")));
        assertEquals(0, countPayments((Long) t[0]));
    }

    @Test
    void apiPaymentAllocationSumGuardsAre400() throws Exception {
        Object[] t = openArInvoice("s2");
        long cust = (Long) t[0];
        long inv = (Long) t[1];
        // Over-allocation (sum > payment): strict-mode mismatch.
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("s2a"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + inv
                                + "\",\"amount\":\"150.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("allocations")));
        // Under-allocation (sum < payment): same strict contract.
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("s2b"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + inv
                                + "\",\"amount\":\"50.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("allocations")));
        // Allocation over the INVOICE balance (sum == payment but
        // beyond the invoice ceiling): the per-invoice ceiling is a
        // 400, not an FK/state 500 — and the payment header inserted
        // before the ceiling check rolls back with it.
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "150.00", "reference", ref("s2c"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + inv
                                + "\",\"amount\":\"150.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("invoice")));
        assertEquals(0, countPayments(cust),
                "none of the rejected payments posted");
    }

    @Test
    void apiPaymentDuplicateInvoiceInListIs400AndRollsBack()
            throws Exception {
        Object[] t = openArInvoice("s3");
        long cust = (Long) t[0];
        long inv = (Long) t[1];
        // The same invoice listed twice: the first allocation pays
        // it, the second collides on the PK (customer_payment_id,
        // invoice_id) — a caller error (400), and the whole payment
        // (header, first allocation, invoice status flip) rolls back.
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", ref("s3"),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + inv
                                + "\",\"amount\":\"50.00\"},"
                                + "{\"invoiceId\":\"" + inv
                                + "\",\"amount\":\"50.00\"}]",
                                List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("invoice")));
        assertEquals(0, countPayments(cust),
                "the rejected payment posted nothing");
        assertEquals("issued", engines.engine().readTx(conn ->
                EngineDb.querySingle(conn,
                        "SELECT status FROM invoices WHERE invoice_id = ?",
                        rs -> rs.getString(1), inv)),
                "the invoice status flip rolled back with it");
    }

    @Test
    void closeFutureEmptyPeriodIs400AndInactiveEquityIs400()
            throws Exception {
        String run = String.valueOf(System.nanoTime());
        long eq = fixtureAccount(run, "equity", true);
        long inactive = fixtureAccount(run, "revenue", false);
        // Future period: SQL-verified empty of posted revenue/expense
        // activity (see class javadoc) — closing it is a validation
        // error ("no revenue or expense activity"), never an empty
        // entry.
        mvc.perform(post("/api/v1/accounting/close")
                .contentType("application/json")
                .content(body("from", FUTURE_FROM.toString(),
                        "to", FUTURE_TO.toString(),
                        "equityAccountId", String.valueOf(eq))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("activity")));
        // Inactive equity account -> 400.
        mvc.perform(post("/api/v1/accounting/close")
                .contentType("application/json")
                .content(body("from", FUTURE_FROM.toString(),
                        "to", FUTURE_TO.toString(),
                        "equityAccountId", String.valueOf(inactive))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("active")));
        assertEquals(0, plantedEntries.size());
    }
}
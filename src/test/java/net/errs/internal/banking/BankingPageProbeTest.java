package net.errs.internal.banking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * QA probe battery fx-probe-banking-pages (dev profile, shared
 * disposable MariaDB, marker-scoped PBP fixtures): the 36-mapping
 * BankingPageController matrix end to end — accounts/types CRUD +
 * search + print, register create/void/clear/stub/print-marked/print,
 * recon + anchor, deposit list/create/detail/print, drawer day +
 * use-cash-draw, pay-types CRUD + quick-list — plus the recurring
 * edge classes (F4 field width vs the migration-0022 schema in BOTH
 * profiles, F7 reference existence, F9 date/number parse, F8 bind
 * parity against SQL ground truth) and the state-machine edges
 * (void/clear balance recompute, double-day-open, anchor with no
 * transactions, use-cash-draw toggle).
 *
 * Baseline verified 2026-12-18: every banking table 0 rows on the
 * dev DB (pay_types carries the 11 ambient 0024 import rows; the
 * battery only adds/removes PBP-prefixed ones). Fixtures are planted
 * through BankingService / the page POST paths and deleted in
 * @AfterEach — nothing asserts against ambient rows beyond the
 * shop-363 anchor the dev profile requires. Prior coverage (not
 * duplicated): BankingPageTest (skeleton + legacy prompts),
 * BankingServiceTest (service happy paths), BankingReportsTest
 * (report families), AutosImportBankingCwTest (CW* import).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class BankingPageProbeTest {

    private static final String TODAY = TestEnv.dbToday().toString();

    @Autowired
    MockMvc mvc;

    @Autowired
    DataSource ds;

    @Autowired
    BankingService banking;

    // ------------------------------------------------------------------
    // fixture floor (marker PBP, shop 363)
    // ------------------------------------------------------------------

    private long floorAccountId;
    private long floorTypeId; // PBP-Type
    private long regularPayTypeId; // PBP-Regular
    private long otPayTypeId; // PBP-OT -> PBP-Regular

    @BeforeEach
    void plantFloor() throws Exception {
        banking.saveBankAccountType("PBP-Type");
        floorAccountId = account("PBP-100", "First Bank PBP", 1001L);
        // register fixtures — explicit check dates anchor to the DB
        // clock (no JVM/DB divergence between 19:00 and midnight).
        check(floorAccountId, "PBP Payee A", "25.00", "PBP memo A");
        check(floorAccountId, "PBP Payee B", "50.00", null);
        transaction(floorAccountId, "Deposit", null, null, "100.00",
                "PBP memo D");
        transaction(floorAccountId, "Service Charge", "PBP Charge",
                "5.00", null, null);
        transaction(floorAccountId, "Returned Check", "PBP Returned",
                "2.50", null, null);
        receipt("PBP-REC-1", "Cash", "10.00");
        receipt("PBP-REC-2", "CHECK", "20.00");
        banking.saveDrawerDay(TestEnv.dbToday(),
                new BigDecimal("50.00"));
        Map<String, String> regular = new LinkedHashMap<>();
        regular.put("payDesc", "PBP-Regular");
        regularPayTypeId = banking.savePayType(regular, null);
        Map<String, String> ot = new LinkedHashMap<>();
        ot.put("payDesc", "PBP-OT");
        ot.put("otEnabled", "true");
        ot.put("otPayTypeId", String.valueOf(regularPayTypeId));
        otPayTypeId = banking.savePayType(ot, null);
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE sl FROM check_stub_lines sl"
                    + " JOIN check_transactions t"
                    + " ON t.trans_id = sl.trans_id WHERE"
                    + " t.shop_id = 363 AND (t.payee LIKE 'PBP%'"
                    + " OR t.memo LIKE 'PBP%')");
            EngineDb.exec(c, "DELETE dl FROM deposit_links dl"
                    + " JOIN check_transactions t"
                    + " ON t.trans_id = dl.trans_id WHERE"
                    + " t.shop_id = 363 AND (t.payee LIKE 'PBP%'"
                    + " OR t.memo LIKE 'PBP%')");
            EngineDb.exec(c, "DELETE dl FROM deposit_links dl"
                    + " JOIN customer_payments p"
                    + " ON p.customer_payment_id = dl.customer_payment_id"
                    + " WHERE p.shop_id = 363"
                    + " AND p.reference LIKE 'PBP%'");
            EngineDb.exec(c, "DELETE FROM check_transactions WHERE"
                    + " shop_id = 363 AND (payee LIKE 'PBP%'"
                    + " OR memo LIKE 'PBP%')");
            EngineDb.exec(c, "DELETE FROM customer_payments WHERE"
                    + " shop_id = 363 AND reference LIKE 'PBP%'");
            EngineDb.exec(c, "DELETE FROM check_payees WHERE shop_id = 363"
                    + " AND payee_name LIKE 'PBP%'");
            EngineDb.exec(c, "DELETE FROM bank_accounts WHERE shop_id = 363"
                    + " AND account_number LIKE 'PBP%'");
            EngineDb.exec(c, "DELETE FROM bank_account_types WHERE"
                    + " shop_id = 363 AND type_name LIKE 'PBP%'");
            EngineDb.exec(c, "DELETE FROM pay_types WHERE shop_id = 363"
                    + " AND pay_desc LIKE 'PBP%'");
            EngineDb.exec(c, "DELETE FROM cash_drawer_days WHERE"
                    + " shop_id = 363 AND cash_date IN (?, ?)",
                    TestEnv.dbToday(), TestEnv.dbToday().plusDays(2));
            // the writer-prefs row and the useCashDraw pref are
            // shop-level singles this lane owns on the dev DB
            // (baseline: 0 rows / unset).
            EngineDb.exec(c, "DELETE FROM check_writer_prefs WHERE"
                    + " shop_id = 363");
            EngineDb.exec(c, "DELETE FROM shop_preferences WHERE"
                    + " shop_id = 363 AND pref_key = ?",
                    BankingService.USE_CASH_DRAW_KEY);
        }
    }

    // ------------------------------------------------------------------
    // fixture helpers
    // ------------------------------------------------------------------

    private long account(String number, String bankName,
            Long startingCheckNumber) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("accountNumber", number);
        form.put("bankName", bankName);
        // the floor account carries the floor type so the
        // type-in-use delete guard has something to guard
        form.put("accountType", "PBP-Type");
        if (startingCheckNumber != null) {
            form.put("startingCheckNumber",
                    String.valueOf(startingCheckNumber));
        }
        return banking.saveBankAccount(form, null);
    }

    private long check(long accountId, String payee, String payment,
            String memo) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bankAccountId", String.valueOf(accountId));
        form.put("transType", "Check");
        form.put("payee", payee);
        form.put("paymentAmount", payment);
        form.put("checkDate", TODAY);
        if (memo != null) {
            form.put("memo", memo);
        }
        return banking.saveTransaction(form);
    }

    private long transaction(long accountId, String transType,
            String payee, String payment, String deposit,
            String memo) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bankAccountId", String.valueOf(accountId));
        form.put("transType", transType);
        form.put("checkDate", TODAY);
        if (payee != null) {
            form.put("payee", payee);
        }
        if (payment != null) {
            form.put("paymentAmount", payment);
        }
        if (deposit != null) {
            form.put("depositAmount", deposit);
        }
        if (memo != null) {
            form.put("memo", memo);
        }
        return banking.saveTransaction(form);
    }

    private long receipt(String ref, String method, String amount)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            Long customer = EngineDb.querySingle(c,
                    "SELECT MIN(customer_id) FROM customers",
                    rs -> rs.getLong(1));
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (363, ?, 'receipt', ?, ?, NOW(6),"
                    + " ?)", customer, method, new BigDecimal(amount), ref);
        }
    }

    private long transId(String payee) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT trans_id FROM check_transactions WHERE"
                    + " shop_id = 363 AND payee = ?"
                    + " ORDER BY trans_id DESC",
                    rs -> rs.getLong(1), payee);
        }
    }

    private long payTypeId(String desc) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT pay_type_id FROM pay_types WHERE shop_id = 363"
                    + " AND pay_desc = ?", rs -> rs.getLong(1), desc);
        }
    }

    private long countOf(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c, sql, rs -> rs.getLong(1), args);
            return n == null ? 0 : n;
        }
    }

    private String html(String url) throws Exception {
        return mvc.perform(get(url)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static String repeat(char c, int n) {
        return String.valueOf(c).repeat(n);
    }

    /** MockMvc params() takes a MultiValueMap; form maps wrap. */
    private static org.springframework.util.MultiValueMap<String, String>
            multi(Map<String, String> form) {
        var values = new org.springframework.util.LinkedMultiValueMap<
                String, String>();
        values.setAll(form);
        return values;
    }

    private static final String OVER_WIDTH_MONEY =
            "999999999999999999"; // 18 integer digits > DECIMAL(19,2)
    private static final String AT_WIDTH_MONEY =
            "99999999999999999"; // 17 integer digits, exactly at width

    // ------------------------------------------------------------------
    // accounts + types (frmBankAccounts / frmBankSearchDialog /
    //  frmBankPrintDialog / tblCWTypeofAccount)
    // ------------------------------------------------------------------

    @Test
    void accountsListSearchEditAndNav() throws Exception {
        String page = html("/accounting/banking/accounts");
        assertTrue(page.contains("PBP-100"), "account lists");
        assertTrue(page.contains("First Bank PBP"), "bank name lists");
        assertTrue(page.contains("PBP-Type"), "type lists");
        // nav registration (CONVENTIONS §3): the menu carries the
        // sibling banking routes
        assertTrue(page.contains("/accounting/banking/register"),
                "menubar registers Check Register");
        assertTrue(page.contains("/accounting/banking/drawer"),
                "menubar registers Cash Drawer");
        assertTrue(page.contains("/accounting/banking/pay-types"),
                "menubar registers Payroll Pay Types");

        // frmBankSearchDialog domain: By Account Type / By Bank Account
        // Number / By Bank Name + negative controls (QA: q=zzznomatch
        // -> 0 rows; fragments come from data columns, ci-collation
        // aware — lowercased fragments match on both sides).
        assertEquals(1, banking.bankAccounts("accountType", "PBP-Type")
                .size());
        assertEquals(1,
                banking.bankAccounts("accountNumber", "PBP-100").size());
        assertTrue(banking.bankAccounts("bankName", "pbp").size() >= 1);
        assertEquals(0,
                banking.bankAccounts("bankName", "zzznomatch").size());
        assertTrue(html("/accounting/banking/accounts"
                + "?searchType=bankName&searchText=pbp")
                .contains("PBP-100"));
        assertTrue(html("/accounting/banking/accounts"
                + "?searchType=bankName&searchText=zzznomatch")
                .contains("No bank accounts"),
                "negative control renders the empty state");
        // unknown search type WITH text is a 400; text-less search is
        // the unfiltered list
        assertEquals(400, mvc.perform(get("/accounting/banking/accounts")
                .param("searchType", "nope")
                .param("searchText", "x")).andReturn()
                .getResponse().getStatus());
        assertTrue(banking.bankAccounts("nope", null).size() >= 1);

        // edit form: cell values come from <input value> attrs (QA-2:
        // text-only stripping would report the inputs empty)
        String edit = html("/accounting/banking/accounts/"
                + floorAccountId);
        assertTrue(edit.contains("value=\"PBP-100\""),
                "account number round-trips through the input value");
        assertTrue(edit.contains("value=\"First Bank PBP\""),
                "bank name round-trips");
        assertTrue(edit.contains("value=\"1001\""),
                "starting check number round-trips");

        // update path (POST /accounts/{id})
        Map<String, String> editForm = new LinkedHashMap<>();
        editForm.put("accountNumber", "PBP-100");
        editForm.put("bankName", "Renamed PBP Bank");
        editForm.put("accountType", "PBP-Type");
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts/"
                + floorAccountId)
                .params(multi(editForm))).andReturn().getResponse().getStatus());
        assertEquals("Renamed PBP Bank",
                banking.bankAccount(floorAccountId).bankName());
        // duplicate number against the sibling account is a 409
        account("PBP-101", "Sibling PBP", null);
        assertEquals(409, mvc.perform(post("/accounting/banking/accounts/"
                + floorAccountId).param("accountNumber", "PBP-101")
                .param("bankName", "Dup")).andReturn()
                .getResponse().getStatus());

        // 404 / 400 contracts on the id routes
        assertEquals(404, mvc.perform(get("/accounting/banking/accounts/"
                + 999999)).andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/accounts/"
                + "abc")).andReturn().getResponse().getStatus());
        // the types routes are POST-only: GET falls through to the
        // accounts/{id} route and the non-numeric id is a 400 (F9)
        assertEquals(400, mvc.perform(get("/accounting/banking/accounts/"
                + "types")).andReturn().getResponse().getStatus());
    }

    @Test
    void accountTypeCrudAndGuards() throws Exception {
        // create + duplicate + blank + width (cap exists — GREEN
        // control on the pre-existing accountType cap shape)
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts/"
                + "types").param("typeName", "PBP-Type2"))
                .andReturn().getResponse().getStatus());
        assertEquals(409, mvc.perform(post("/accounting/banking/accounts/"
                + "types").param("typeName", "PBP-Type2"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts/"
                + "types").param("typeName", "   "))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts/"
                + "types").param("typeName", repeat('T', 51)))
                .andReturn().getResponse().getStatus());
        assertTrue(banking.bankAccountTypes().contains("PBP-Type2"));
        // delete the unused type; the in-use type is a 409 guard
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts/"
                + "types/delete").param("typeName", "PBP-Type2"))
                .andReturn().getResponse().getStatus());
        assertFalse(banking.bankAccountTypes().contains("PBP-Type2"));
        assertEquals(409, mvc.perform(post("/accounting/banking/accounts/"
                + "types/delete").param("typeName", "PBP-Type"))
                .andReturn().getResponse().getStatus());
        // unknown type name is a silent no-op (documented probe: the
        // delete carries no existence check — report-only finding)
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts/"
                + "types/delete").param("typeName", "PBP-NoSuch"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void accountWriteEdgesF4F7F9() throws Exception {
        // F9: malformed dates / money through the form boundary
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-D1")
                .param("bankName", "X")
                .param("lastStatementDate", "2026-13-45"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-D2")
                .param("bankName", "X")
                .param("lastStatementBalance", "abc"))
                .andReturn().getResponse().getStatus());
        // required fields
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("bankName", "X"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-D3"))
                .andReturn().getResponse().getStatus());
        // duplicate per shop (uq_bank_account_number)
        assertEquals(409, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-100")
                .param("bankName", "Dup Bank"))
                .andReturn().getResponse().getStatus());
        // delete guard: transactions keep the account's history
        assertEquals(409, mvc.perform(post("/accounting/banking/accounts/"
                + floorAccountId + "/delete"))
                .andReturn().getResponse().getStatus());
        long spare = account("PBP-SPARE", "Spare PBP", null);
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts/"
                + spare + "/delete"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post("/accounting/banking/accounts/"
                + spare + "/delete"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void accountF4WidthEdges() throws Exception {
        // F4: field width vs the migration-0022 schema (VARCHAR(50)).
        // accountNumber / bankName carry NO service-side cap today —
        // over-width input escapes as the MySQL 1406 Invariant 500 on
        // dev and the strict H2 VARCHAR error on portable (the
        // OC-notes lane's shape). accountType / ABA / address fields
        // already cap at 50 (GREEN controls).
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", repeat('N', 51))
                .param("bankName", "Width Bank"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-W2")
                .param("bankName", repeat('B', 51)))
                .andReturn().getResponse().getStatus());
        // exactly-at-width control persists (QA F4: at-width accepted)
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP" + repeat('A', 47))
                .param("bankName", repeat('K', 50))
                .param("abaNumber", repeat('Z', 50)))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-W3")
                .param("bankName", "Width Bank")
                .param("accountType", repeat('T', 51)))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-W4")
                .param("bankName", "Width Bank")
                .param("abaNumber", repeat('Z', 51)))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void accountMoneyWidthEdgesF4() throws Exception {
        // F4 money class: DECIMAL(19,2) integer-part overflow escapes
        // as the database Invariant 500 today (Money.fitWidth is the
        // house shape — AutosImport's banking block already uses it).
        assertEquals(400, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-M1")
                .param("bankName", "Money Width Bank")
                .param("lastStatementBalance", OVER_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBP-M2")
                .param("bankName", "Money Width Bank")
                .param("lastStatementBalance", AT_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        assertEquals(0, new BigDecimal(AT_WIDTH_MONEY).compareTo(
                banking.bankAccount(payId("PBP-M2")).lastStatementBalance()),
                "exactly-at-width persists");
    }

    private long payId(String number) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT bank_account_id FROM bank_accounts WHERE"
                    + " shop_id = 363 AND account_number = ?",
                    rs -> rs.getLong(1), number);
        }
    }

    // ------------------------------------------------------------------
    // print accounts (frmBankPrintDialog)
    // ------------------------------------------------------------------

    @Test
    void printAccountsModes() throws Exception {
        String all = html("/accounting/banking/print/accounts"
                + "?mode=all&title1=PBP Title One&title2=PBP Title Two");
        assertTrue(all.contains("PBP-100"), "all mode lists accounts");
        assertTrue(all.contains("PBP Title One"), "first title prints");
        assertTrue(all.contains("PBP Title Two"), "second title prints");
        String current = html("/accounting/banking/print/accounts"
                + "?mode=current&id=" + floorAccountId);
        assertTrue(current.contains("PBP-100"), "current prints the row");
        assertTrue(html("/accounting/banking/print/accounts"
                + "?mode=range").contains("PBP-100"),
                "range mode prints the maintained accounts");
        assertEquals(400, mvc.perform(get("/accounting/banking/print/"
                + "accounts").param("mode", "zzz"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/print/"
                + "accounts").param("mode", "current"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/accounting/banking/print/"
                + "accounts").param("mode", "current")
                .param("id", "999999"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/print/"
                + "accounts").param("mode", "current")
                .param("id", "abc"))
                .andReturn().getResponse().getStatus());
    }

    // ------------------------------------------------------------------
    // register (frmCheckWriter / zCheck Register / frmCheckSearchDialog)
    // ------------------------------------------------------------------

    @Test
    void registerListSearchAndToggles() throws Exception {
        String page = html("/accounting/banking/register?account="
                + floorAccountId);
        assertTrue(page.contains("PBP Payee A"), "register lists payees");
        assertTrue(page.contains("PBP memo A"), "memo lists");
        assertTrue(page.contains("1004"),
                "next check number = max(starting, used) + 1");

        // uncleared-only toggle (legacy Uncleared Only)
        assertTrue(html("/accounting/banking/register?account="
                + floorAccountId + "&view=uncleared")
                .contains("PBP Payee A"));

        // frmCheckSearchDialog domain + SQL-backed parity (F8: the
        // binds go through Boundary parses; seeded rows prove them)
        assertEquals(1, banking.register(floorAccountId, "all",
                "checkNumber", "1002").size());
        // ci-collation aware: the lowercased fragment matches every
        // PBP payee (checks + charge + returned check) on both sides
        assertEquals(4, banking.register(floorAccountId, "all",
                "payee", "pbp").size());
        assertEquals(4L, countOf("SELECT COUNT(*) FROM check_transactions"
                + " WHERE shop_id = 363 AND bank_account_id = ?"
                + " AND payee LIKE '%pbp%'", floorAccountId),
                "SQL ground truth agrees on the ci substring");
        assertEquals(1, banking.register(floorAccountId, "all",
                "memoKeyword", "PBP memo A").size());
        assertEquals(2, banking.register(floorAccountId, "all",
                "adjustmentType", "Check").size());
        assertEquals(1, banking.register(floorAccountId, "all",
                "adjustmentType", "Deposit").size());
        assertEquals(5, banking.register(floorAccountId, "all",
                "depositDate", TODAY).size(),
                "date search finds the fixture day");
        assertEquals(5, countOf("SELECT COUNT(*) FROM check_transactions"
                + " WHERE shop_id = 363 AND bank_account_id = ?"
                + " AND check_date = ?", floorAccountId,
                java.sql.Date.valueOf(TODAY)),
                "SQL ground truth agrees on the fixture day");
        assertEquals(0, banking.register(floorAccountId, "all",
                "payee", "zzznomatch").size());
        assertEquals(400, mvc.perform(get("/accounting/banking/register")
                .param("account", String.valueOf(floorAccountId))
                .param("searchType", "nope")
                .param("searchText", "x"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/register")
                .param("account", String.valueOf(floorAccountId))
                .param("searchType", "depositDate")
                .param("searchText", "2026-13-45"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/register")
                .param("account", String.valueOf(floorAccountId))
                .param("searchType", "checkNumber")
                .param("searchText", "abc"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/accounting/banking/register")
                .param("account", "999999"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/register")
                .param("account", "abc"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void registerWriteEdgesF7F9Money() throws Exception {
        // F7: account reference before INSERT
        assertEquals(404, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId", "999999")
                .param("transType", "Check").param("payee", "PBP X")
                .param("paymentAmount", "1.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("transType", "Check")
                .param("payee", "PBP X").param("paymentAmount", "1.00"))
                .andReturn().getResponse().getStatus());
        // trans type domain + per-type amount rules
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Nope"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check")
                .param("paymentAmount", "5.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP Z")
                .param("paymentAmount", "0"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP Z")
                .param("paymentAmount", "-5.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Deposit")
                .param("depositAmount", "0"))
                .andReturn().getResponse().getStatus());
        // F9: explicit check number edges
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP Z")
                .param("paymentAmount", "5.00")
                .param("checkNumber", "-1"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP Z")
                .param("paymentAmount", "5.00")
                .param("checkNumber", "abc"))
                .andReturn().getResponse().getStatus());
        // duplicate explicit number (non-void Checks): service-level
        // Duplicate + the page 409 contract
        Map<String, String> dup = new LinkedHashMap<>();
        dup.put("bankAccountId", String.valueOf(floorAccountId));
        dup.put("transType", "Check");
        dup.put("payee", "PBP Dup");
        dup.put("paymentAmount", "5.00");
        dup.put("checkNumber", "1002");
        assertThrows(net.errs.engine.ErrsException.Duplicate.class,
                () -> banking.saveTransaction(dup));
        assertEquals(409, mvc.perform(post("/accounting/banking/register/"
                + "transactions").params(multi(dup)))
                .andReturn().getResponse().getStatus());
        // voided numbers free up for explicit reuse (documented
        // service semantics — the dup filter excludes void rows)
        long bId = transId("PBP Payee B");
        banking.setVoided(bId, true);
        Map<String, String> reuse = new LinkedHashMap<>(dup);
        reuse.put("payee", "PBP Reuse");
        reuse.put("checkNumber", "1003"); // B's number, now voided
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions").params(multi(reuse)))
                .andReturn().getResponse().getStatus());
        banking.setVoided(bId, false);

        // F4 money width on the register surface (payment + deposit)
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP W")
                .param("paymentAmount", OVER_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Deposit")
                .param("depositAmount", OVER_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Deposit").param("payee", "PBP Dep2")
                .param("depositAmount", AT_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());

        // F4 text width: payee / memo / voucher caps already exist
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check")
                .param("payee", repeat('P', 51))
                .param("paymentAmount", "1.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP W2")
                .param("paymentAmount", "1.00")
                .param("memo", repeat('M', 151)))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions").param("bankAccountId",
                String.valueOf(floorAccountId))
                .param("transType", "Check").param("payee", "PBP W3")
                .param("paymentAmount", "1.00")
                .param("voucher", repeat('V', 256)))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void voidClearRecomputeBalances() throws Exception {
        // multi-transaction fixture: three checks 100/50/25 on a
        // dedicated account; the running Balance is the legacy Field20
        // DSum (deposits - payments over non-void rows).
        long id = account("PBP-VOID", "Void Bank PBP", 1L);
        long a = check(id, "PBP VA", "100.00", null);
        long b = check(id, "PBP VB", "50.00", null);
        long c = check(id, "PBP VC", "25.00", null);
        List<BankingService.RegisterRow> rows =
                banking.register(id, "all", null, null);
        assertEquals(new BigDecimal("-100.00"), rows.get(0).balance());
        assertEquals(new BigDecimal("-150.00"), rows.get(1).balance());
        assertEquals(new BigDecimal("-175.00"), rows.get(2).balance());

        // void the middle through the PAGE POST path; the balance
        // recomputes on read (void rows drop out of the DSum)
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions/" + b + "/void")
                .param("bankAccountId", String.valueOf(id))
                .param("voided", "true"))
                .andReturn().getResponse().getStatus());
        rows = banking.register(id, "all", null, null);
        assertEquals(new BigDecimal("-100.00"), rows.get(0).balance());
        assertEquals(new BigDecimal("-100.00"), rows.get(1).balance(),
                "void rows add nothing to the running balance");
        assertEquals(new BigDecimal("-125.00"), rows.get(2).balance());
        // unvoid restores
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions/" + b + "/void")
                .param("bankAccountId", String.valueOf(id))
                .param("voided", "false"))
                .andReturn().getResponse().getStatus());
        assertEquals(new BigDecimal("-150.00"),
                banking.register(id, "all", null, null).get(1).balance());

        // clear toggle through the page; the uncleared view follows.
        // Assertions read the rendered Balance cells, not the payee
        // text: the register page carries a payee datalist that keeps
        // every remembered payee on the page regardless of the row
        // filter (text-only assertions would read as phantom hits).
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions/" + a + "/clear")
                .param("bankAccountId", String.valueOf(id))
                .param("cleared", "true"))
                .andReturn().getResponse().getStatus());
        assertEquals(2, banking.register(id, "uncleared", null, null)
                .size());
        // the uncleared view is window-local: the running Balance
        // recomputes over the RETURNED rows only (the documented
        // windowed-Balance semantics — BankingReportsTest asserts the
        // same shape), so VB/VC carry -50.00/-75.00 here, never the
        // all-view -150.00/-175.00.
        String unclearedPage = html("/accounting/banking/register?account="
                + id + "&view=uncleared");
        assertTrue(unclearedPage.contains("-50.00"),
                "uncleared view keeps the uncleared rows (windowed VB)");
        assertTrue(unclearedPage.contains("-75.00"),
                "uncleared view keeps the last row (windowed VC)");
        assertFalse(unclearedPage.contains("-100.00"),
                "cleared VA leaves the uncleared view (its balance"
                + " cell is gone)");
        // balances do not move on clear (legacy: Balance is void-aware
        // only)
        assertEquals(new BigDecimal("-100.00"),
                banking.register(id, "all", null, null).get(0).balance());
    }

    // ------------------------------------------------------------------
    // stub (frmCWStubDetail)
    // ------------------------------------------------------------------

    @Test
    void stubLinesAndPrintMarked() throws Exception {
        long aId = transId("PBP Payee A");
        long bId = transId("PBP Payee B");

        // stub save + render + width cap + empty-lines clear
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions/" + aId + "/stub")
                .param("line1", "PBP stub one")
                .param("line2", "PBP stub two"))
                .andReturn().getResponse().getStatus());
        String stub = html("/accounting/banking/register/transactions/"
                + aId + "/stub");
        assertTrue(stub.contains("PBP stub one"), "stub line 1 renders");
        assertTrue(stub.contains("PBP stub two"), "stub line 2 renders");
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "transactions/" + aId + "/stub")
                .param("line1", repeat('L', 256)))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "transactions/" + aId + "/stub"))
                .andReturn().getResponse().getStatus());
        assertTrue(banking.stubLines(aId).isEmpty(),
                "empty lines clear the stub");
        assertEquals(404, mvc.perform(get("/accounting/banking/register/"
                + "transactions/999999/stub"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/register/"
                + "transactions/abc/stub"))
                .andReturn().getResponse().getStatus());

        // Print Marked Checks: nothing marked is a 400; marked rows
        // carry checked checkboxes and the marked print shows them.
        assertEquals(400, mvc.perform(post("/accounting/banking/register/"
                + "print-marked"))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/register/"
                + "print-marked")
                .param("trans", String.valueOf(aId))
                .param("trans", String.valueOf(bId))
                .param("bankAccountId", String.valueOf(floorAccountId)))
                .andReturn().getResponse().getStatus());
        assertEquals(2L, countOf("SELECT COUNT(*) FROM check_transactions"
                + " WHERE shop_id = 363 AND trans_id IN (?, ?)"
                + " AND printed = TRUE", aId, bId));
        String marked = html("/accounting/banking/register/print?account="
                + floorAccountId + "&mode=marked");
        assertTrue(marked.contains("PBP Payee A"), "marked print lists A");
        assertTrue(marked.contains("PBP Payee B"), "marked print lists B");
    }

    // ------------------------------------------------------------------
    // register print (frmCheckPrintDialog)
    // ------------------------------------------------------------------

    @Test
    void printRegisterModes() throws Exception {
        String base = "/accounting/banking/register/print?account="
                + floorAccountId;
        String register = html(base + "&mode=register");
        assertTrue(register.contains("PBP Payee A"), "register print");
        assertTrue(html(base + "&mode=register&from=" + TODAY
                + "&to=" + TODAY).contains("PBP Payee A"),
                "dated register print");
        assertEquals(400, mvc.perform(get(base + "&mode=register")
                .param("from", TODAY).param("to", "2000-01-01"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get(base + "&mode=register")
                .param("from", "garbage"))
                .andReturn().getResponse().getStatus());

        // range mode: check numbers 1002/1003 are the floor checks
        String range = html(base + "&mode=range&from=1002&to=1003");
        assertTrue(range.contains("PBP Payee A"), "range print lower");
        assertTrue(range.contains("PBP Payee B"), "range print upper");
        assertFalse(range.contains("PBP Charge"),
                "non-Check rows stay out of the range print");
        assertEquals(400, mvc.perform(get(base + "&mode=range")
                .param("from", "1003").param("to", "1002"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get(base + "&mode=range")
                .param("from", "abc"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get(base + "&mode=range")
                .param("to", "1003"))
                .andReturn().getResponse().getStatus());

        // current mode: single check number
        String current = html(base + "&mode=current&numbers=1002");
        assertTrue(current.contains("PBP Payee A"), "current print");
        assertFalse(current.contains("PBP Payee B"),
                "current prints exactly one check");
        assertEquals(400, mvc.perform(get(base + "&mode=current"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get(base + "&mode=current")
                .param("numbers", "abc"))
                .andReturn().getResponse().getStatus());

        // unknown mode + no account at all (fixture floor always has
        // one; the 400 contract is proven on the portable twin)
        assertEquals(400, mvc.perform(get(base + "&mode=zzz"))
                .andReturn().getResponse().getStatus());

        // single-check print face (rptCheckPrint): letterhead, words,
        // ABA/account line; stub variant carries the stub lines
        banking.saveStubLines(transId("PBP Payee A"),
                List.of("PBP stub for print"));
        String check = html("/accounting/banking/print/check/"
                + transId("PBP Payee A"));
        assertTrue(check.contains("PBP Payee A"), "check face payee");
        assertTrue(check.contains("Twenty-Five Dollars"),
                "amount in words (NumWord shape)");
        assertTrue(check.contains("PBP-100"),
                "ABA/account line renders the account number");
        String checkStub = html("/accounting/banking/print/check/"
                + transId("PBP Payee A") + "?stub=1");
        assertTrue(checkStub.contains("PBP stub for print"),
                "stub lines print with the check");
        assertEquals(404, mvc.perform(get("/accounting/banking/print/"
                + "check/999999"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/print/"
                + "check/abc"))
                .andReturn().getResponse().getStatus());
    }

    // ------------------------------------------------------------------
    // recon + anchor (frmCheckReconciliation / frmCheckRecRegister)
    // ------------------------------------------------------------------

    @Test
    void reconControlsAndAnchorStateMachine() throws Exception {
        // floor checkbook = 100 - (25 + 50 + 5 + 2.50) = 17.50
        String recon = html("/accounting/banking/recon?account="
                + floorAccountId + "&bankBalance=10.00");
        assertTrue(recon.contains("Balance Difference"),
                "recon summary renders");
        assertTrue(recon.contains("Unresolved Difference"),
                "unresolved difference renders");
        assertTrue(recon.contains("17.50"),
                "checkbook balance = DSum over non-void rows");
        assertTrue(recon.contains("7.50"),
                "balance difference = checkbook - bank");
        assertTrue(recon.contains("-10.00"),
                "unresolved = difference - uncleared amount");
        assertEquals(400, mvc.perform(get("/accounting/banking/recon")
                .param("account", String.valueOf(floorAccountId))
                .param("bankBalance", "abc"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/accounting/banking/recon")
                .param("account", "999999"))
                .andReturn().getResponse().getStatus());

        // anchor with NO transactions (state-machine edge)
        long fresh = account("PBP-ANCH", "Anchor Bank PBP", null);
        assertEquals(302, mvc.perform(post("/accounting/banking/recon/"
                + "anchor")
                .param("bankAccountId", String.valueOf(fresh))
                .param("lastStatementDate", TODAY)
                .param("lastStatementBalance", "25.00"))
                .andReturn().getResponse().getStatus());
        String anchored = html("/accounting/banking/recon?account="
                + fresh);
        assertTrue(anchored.contains(TODAY + " / 25.00"),
                "anchor round-trips into the recon summary");
        // anchor edges: garbage date, missing account, blank balance
        assertEquals(400, mvc.perform(post("/accounting/banking/recon/"
                + "anchor")
                .param("bankAccountId", String.valueOf(fresh))
                .param("lastStatementDate", "2026-13-45"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post("/accounting/banking/recon/"
                + "anchor").param("bankAccountId", "999999")
                .param("lastStatementDate", TODAY))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/recon/"
                + "anchor")
                .param("bankAccountId", String.valueOf(fresh))
                .param("lastStatementBalance", "10.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(0, new BigDecimal("10.00").compareTo(
                banking.bankAccount(fresh).lastStatementBalance()),
                "blank date clears the anchor date but keeps balance");
        // anchor money width (F4)
        assertEquals(400, mvc.perform(post("/accounting/banking/recon/"
                + "anchor")
                .param("bankAccountId", String.valueOf(fresh))
                .param("lastStatementBalance", OVER_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/recon/"
                + "anchor")
                .param("bankAccountId", String.valueOf(fresh))
                .param("lastStatementBalance", AT_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
    }

    // ------------------------------------------------------------------
    // deposit (frmDeposit / rptDeposit / rptDepositPaySub)
    // ------------------------------------------------------------------

    @Test
    void depositLifecycle() throws Exception {
        // the deposit page lists the unlinked receipts
        String page = html("/accounting/banking/deposit");
        assertTrue(page.contains("PBP-REC-1"), "unlinked receipt 1");
        assertTrue(page.contains("PBP-REC-2"), "unlinked receipt 2");
        assertTrue(page.contains("Unlinked receipts"), "section header");

        long r1 = payIdByRef("PBP-REC-1");
        long r2 = payIdByRef("PBP-REC-2");
        // create: both receipts linked, sum = 30.00, redirect to the
        // detail page
        assertEquals(302, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", String.valueOf(r1))
                .param("payment", String.valueOf(r2))
                .param("checkDate", TODAY)
                .param("memo", "PBP morning deposit"))
                .andReturn().getResponse().getStatus());
        long dep = depositIdByMemo("PBP morning deposit");
        String detail = html("/accounting/banking/deposit/" + dep);
        assertTrue(detail.contains("Deposit Detail Information"),
                "detail header");
        assertTrue(detail.contains("PBP-REC-1")
                && detail.contains("PBP-REC-2"), "linked receipts list");
        assertTrue(detail.contains("30.00"), "deposit total");
        assertTrue(detail.contains("Cash") && detail.contains("CHECK"),
                "rptDepositPaySub per-method grouping");
        String print = html("/accounting/banking/print/deposit/" + dep);
        assertTrue(print.contains("Deposit Detail Information"),
                "print deposit");

        // edges: no selection / unknown receipt / relink / non-deposit
        assertEquals(400, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId)))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", "999999"))
                .andReturn().getResponse().getStatus());
        assertEquals(409, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", String.valueOf(r1)))
                .andReturn().getResponse().getStatus());
        assertEquals(409, mvc.perform(get("/accounting/banking/deposit/"
                + transId("PBP Payee A")))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/accounting/banking/deposit/"
                + 999999))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/deposit/"
                + "abc"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(get("/accounting/banking/print/"
                + "deposit/999999"))
                .andReturn().getResponse().getStatus());

        // F9: malformed deposit date
        assertEquals(400, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", String.valueOf(payIdByRef("PBP-REC-1")))
                .param("checkDate", "2026-13-45"))
                .andReturn().getResponse().getStatus());

        // explicit amount edges (API-shaped writes): negative escapes
        // the CHECK ck_check_deposit as a 500 today (RED), zero is the
        // schema floor (documented), over-width is F4 (RED). Each
        // probe needs an UNLINKED receipt (the relink Duplicate fires
        // before the amount edges).
        long r3 = receipt("PBP-REC-3", "Cash", "5.00");
        long r4 = receipt("PBP-REC-4", "Cash", "5.00");
        assertEquals(400, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", String.valueOf(r3))
                .param("depositAmount", "-5.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", String.valueOf(r4))
                .param("depositAmount", OVER_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        // zero-deposit control: schema CHECK allows >= 0 (documented)
        assertEquals(302, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(floorAccountId))
                .param("payment", String.valueOf(r3))
                .param("memo", "PBP zero deposit")
                .param("depositAmount", "0"))
                .andReturn().getResponse().getStatus());
        // F7: account reference
        assertEquals(404, mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", "999999")
                .param("payment", String.valueOf(r3)))
                .andReturn().getResponse().getStatus());
    }

    private long payIdByRef(String ref) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT customer_payment_id FROM customer_payments"
                    + " WHERE shop_id = 363 AND reference = ?",
                    rs -> rs.getLong(1), ref);
        }
    }

    private long depositIdByMemo(String memo) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT trans_id FROM check_transactions WHERE"
                    + " shop_id = 363 AND memo = ? ORDER BY trans_id"
                    + " DESC", rs -> rs.getLong(1), memo);
        }
    }

    // ------------------------------------------------------------------
    // drawer (frmCashBegin / frmCashDate / frmCashDrawToday /
    //  frmCashDrawEdit + Sub / rptCashDraw)
    // ------------------------------------------------------------------

    @Test
    void drawerDayUseCashDrawAndRange() throws Exception {
        LocalDate day = TestEnv.dbToday().plusDays(2);
        // dedicated day: open, re-open (double-day-open updates the
        // same row — uq_cash_drawer_day), totals
        assertEquals(302, mvc.perform(post("/accounting/banking/drawer/"
                + "day").param("cashDate", day.toString())
                .param("beginningBalance", "75.00"))
                .andReturn().getResponse().getStatus());
        String drawer = html("/accounting/banking/drawer?date=" + day);
        assertTrue(drawer.contains("75.00"), "beginning balance renders");
        assertTrue(drawer.contains("Day maintained"),
                "maintained-day marker");
        assertEquals(302, mvc.perform(post("/accounting/banking/drawer/"
                + "day").param("cashDate", day.toString())
                .param("beginningBalance", "80.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(0, new BigDecimal("80.00").compareTo(
                banking.drawerDay(day).beginningBalance()),
                "double-day-open updates in place");

        // tender totals: plant a CHECK tender inside the day bucket —
        // ending = BeginBalance + Checks + Cash (rptCashDraw)
        try (Connection c = ds.getConnection()) {
            Long customer = EngineDb.querySingle(c,
                    "SELECT MIN(customer_id) FROM customers",
                    rs -> rs.getLong(1));
            EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (363, ?, 'receipt', 'CHECK',"
                    + " 5.00, ?, 'PBP-DRAW-TENDER')", customer,
                    java.sql.Timestamp.valueOf(
                            day.atTime(12, 0)));
        }
        BankingService.DrawerTotals totals = banking.drawerTotals(day);
        assertTrue(totals.checks().compareTo(
                new BigDecimal("5.00")) >= 0,
                "planted CHECK tender is inside the bucket");
        assertEquals(0, totals.ending().compareTo(
                totals.beginBalance().add(totals.checks())
                        .add(totals.cash())),
                "ending = begin + checks + cash");
        assertTrue(html("/accounting/banking/print/drawer?date=" + day)
                .contains("Cash Drawer Reconciliation"),
                "rptCashDraw print");
        // cleanup of the tender (reference-scoped)
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM customer_payments WHERE"
                    + " shop_id = 363 AND reference = 'PBP-DRAW-TENDER'");
        }

        // F9 edges: garbage date, missing date, inverted range
        assertEquals(400, mvc.perform(get("/accounting/banking/drawer")
                .param("date", "garbage"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/print/"
                + "drawer").param("date", "garbage"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/drawer/"
                + "day").param("beginningBalance", "10.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(get("/accounting/banking/drawer")
                .param("from", day.toString())
                .param("to", day.minusDays(1).toString()))
                .andReturn().getResponse().getStatus());

        // negative + over-width beginning balance (F4 money)
        assertEquals(400, mvc.perform(post("/accounting/banking/drawer/"
                + "day").param("cashDate", day.toString())
                .param("beginningBalance", "-1.00"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/drawer/"
                + "day").param("cashDate", day.toString())
                .param("beginningBalance", OVER_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/drawer/"
                + "day").param("cashDate", day.toString())
                .param("beginningBalance", AT_WIDTH_MONEY))
                .andReturn().getResponse().getStatus());

        // frmCashDate range: the maintained days list (newest first)
        String range = html("/accounting/banking/drawer?from="
                + day.minusDays(1) + "&to=" + day.plusDays(1));
        assertTrue(range.contains(day.toString()),
                "range lists the maintained day");
        assertTrue(html("/accounting/banking/drawer?from=" + day
                + "&to=" + day.plusDays(5))
                .contains("Cash drawer"), "open-ended range renders");

        // legacy "Use Cash Draw" preference gate (cboUseCash)
        assertEquals(302, mvc.perform(post("/accounting/banking/drawer/"
                + "use-cash-draw").param("useCashDraw", "No"))
                .andReturn().getResponse().getStatus());
        assertFalse(banking.useCashDraw());
        assertTrue(html("/accounting/banking/drawer")
                .contains("set to No"), "No gate renders the hint");
        assertEquals(302, mvc.perform(post("/accounting/banking/drawer/"
                + "use-cash-draw").param("useCashDraw", "Yes"))
                .andReturn().getResponse().getStatus());
        assertTrue(banking.useCashDraw());
        assertFalse(html("/accounting/banking/drawer")
                .contains("set to No"), "Yes restores the enabled gate");
    }

    // ------------------------------------------------------------------
    // pay types (frmPRPayType / frmPRTypeQuickList /
    //  frmPRPayTypeNotInList)
    // ------------------------------------------------------------------

    @Test
    void payTypeCrudAndQuickList() throws Exception {
        String page = html("/accounting/banking/pay-types");
        assertTrue(page.contains("PBP-Regular"), "pay types list");
        assertTrue(page.contains("PBP-OT"), "OT pay type lists");

        // create + duplicate + width caps (payDesc 20 / shortName 8)
        assertEquals(302, mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", "PBP-New")
                .param("shortName", "New"))
                .andReturn().getResponse().getStatus());
        assertEquals(409, mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", "PBP-New"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", repeat('D', 21)))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", "PBP-Wide")
                .param("shortName", repeat('S', 9)))
                .andReturn().getResponse().getStatus());
        long newId = payTypeId("PBP-New");

        // update path
        assertEquals(302, mvc.perform(post("/accounting/banking/pay-types/"
                + newId).param("payDesc", "PBP-New2"))
                .andReturn().getResponse().getStatus());
        assertEquals("PBP-New2", banking.payType(newId).payDesc());
        assertEquals(400, mvc.perform(post("/accounting/banking/pay-types/"
                + newId).param("payDesc", repeat('D', 21)))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post("/accounting/banking/pay-types/"
                + 999999).param("payDesc", "PBP-Gone"))
                .andReturn().getResponse().getStatus());

        // F7: defaultExpAcct validated against ledger_accounts
        assertEquals(400, mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", "PBP-BadAcct")
                .param("defaultExpAcct", "999999"))
                .andReturn().getResponse().getStatus());
        // F7: otPayTypeId must reference an existing pay type (the
        // delete guard already proves the reference matters)
        assertEquals(400, mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", "PBP-Dangle")
                .param("otPayTypeId", "999999"))
                .andReturn().getResponse().getStatus());

        // delete guard: the OT type of another pay type blocks
        assertEquals(409, mvc.perform(post("/accounting/banking/pay-types/"
                + regularPayTypeId + "/delete"))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/pay-types/"
                + otPayTypeId + "/delete"))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/pay-types/"
                + regularPayTypeId + "/delete"))
                .andReturn().getResponse().getStatus());
        assertEquals(302, mvc.perform(post("/accounting/banking/pay-types/"
                + newId + "/delete"))
                .andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post("/accounting/banking/pay-types/"
                + newId + "/delete"))
                .andReturn().getResponse().getStatus());

        // frmPRTypeQuickList: the double-click picker (runs after the
        // delete ladder above, so only ambient rows remain — the
        // F7 dangling check is the 1256 probe above)
        String quick = html("/accounting/banking/pay-types/quick-list");
        assertTrue(quick.contains("Salary"), "quick list renders ambient");
        assertTrue(quick.contains("PayTypeID"), "quick list columns");
    }

    // ------------------------------------------------------------------
    // writer prefs (tblCWPreferences letterhead)
    // ------------------------------------------------------------------

    @Test
    void writerPrefsUpsertAndDefaultAccount() throws Exception {
        Map<String, String> prefs = new LinkedHashMap<>();
        prefs.put("companyName", "PBP Letterhead Co");
        prefs.put("street", "1 PBP Street");
        prefs.put("cityStateZip", "PBPville PS 12345");
        prefs.put("phoneNumber", "555-0100");
        prefs.put("defaultBankAccountNumber", "PBP-100");
        assertEquals(302, mvc.perform(post("/accounting/banking/prefs")
                .params(multi(prefs)))
                .andReturn().getResponse().getStatus());
        assertEquals("PBP Letterhead Co",
                banking.writerPrefs().get("companyName"));
        Long def = banking.defaultBankAccountId();
        assertNotNull(def);
        assertEquals(floorAccountId, def,
                "the maintained default resolves as the writer default");
        // the letterhead renders on the register page
        assertTrue(html("/accounting/banking/register")
                .contains("PBP Letterhead Co"),
                "prefs render through the register form");
        // unknown default account is rejected (F7 shape)
        Map<String, String> bad = new LinkedHashMap<>(prefs);
        bad.put("defaultBankAccountNumber", "999");
        assertEquals(400, mvc.perform(post("/accounting/banking/prefs")
                .params(multi(bad)))
                .andReturn().getResponse().getStatus());
        assertEquals(1L, countOf("SELECT COUNT(*) FROM"
                + " check_writer_prefs WHERE shop_id = 363"),
                "re-save keeps the single prefs row (upsert)");
        // F4 width cap on the letterhead fields (GREEN controls — the
        // caps already exist)
        Map<String, String> wide = new LinkedHashMap<>();
        wide.put("companyName", repeat('C', 51));
        assertEquals(400, mvc.perform(post("/accounting/banking/prefs")
                .params(multi(wide)))
                .andReturn().getResponse().getStatus());
    }
}
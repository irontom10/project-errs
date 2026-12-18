package net.errs.internal.banking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Banking lane parity (round-8 wave C): frmBankAccounts, frmCheckWriter
 * register, frmDeposit, frmCashDrawer family, frmPRPayType over the
 * migration-0022 tables. Evidence: kb/03-db-schema-raw.sql:280-337,
 * kb/08 §8.1/§8.2, corpus 9159-9240 (bank search/print), 10786-10794
 * (cash begin prompt), 11300-11450 (register/recon), 77782-79530 (pay
 * types). Every test plants a scoped fixture and deletes it afterwards;
 * nothing asserts against ambient data.
 */
class BankingServiceTest {

    private Env env;
    private Handles h;
    private DataSource ds;
    private BankingService banking;

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        ds = TestEnv.dataSource();
        banking = new BankingService(ds, new ShopContext(ds, h.shopId()));
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (String table : new String[] {"check_stub_lines",
                    "deposit_links", "check_transactions", "check_payees",
                    "check_writer_prefs", "cash_drawer_days",
                    "bank_accounts", "bank_account_types", "pay_types",
                    "customer_payments"}) {
                EngineDb.exec(c, "DELETE FROM " + table
                        + " WHERE shop_id = ?", h.shopId());
            }
            EngineDb.exec(c, "DELETE FROM shop_preferences WHERE shop_id"
                    + " = ? AND pref_key = ?", h.shopId(),
                    BankingService.USE_CASH_DRAW_KEY);
        }
        TestEnv.closeAll(env);
    }

    // ---- fixtures ---------------------------------------------------------

    private long account(String number, String bankName,
            Long startingCheckNumber) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("accountNumber", number);
        form.put("bankName", bankName);
        if (startingCheckNumber != null) {
            form.put("startingCheckNumber",
                    String.valueOf(startingCheckNumber));
        }
        return banking.saveBankAccount(form, null);
    }

    private long receipt(String method, String amount) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id,"
                    + " customer_id, payment_kind, payment_method, amount,"
                    + " received_at) VALUES (?, ?, 'receipt', ?, ?, NOW(6))",
                    h.shopId(), h.customerId(), method,
                    new BigDecimal(amount));
        }
    }

    private Map<String, String> checkForm(long accountId, String payee,
            String payment) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bankAccountId", String.valueOf(accountId));
        form.put("transType", "Check");
        form.put("payee", payee);
        form.put("paymentAmount", payment);
        return form;
    }

    // ---- empty states -----------------------------------------------------

    @Test
    void emptyShopStates() {
        assertTrue(banking.bankAccounts(null, null).isEmpty());
        assertTrue(banking.bankAccountTypes().isEmpty());
        assertTrue(banking.payees().isEmpty());
        assertTrue(banking.payTypes().isEmpty());
        assertTrue(banking.unlinkedReceipts().isEmpty());
        assertNull(banking.defaultBankAccountId());
        assertTrue(banking.useCashDraw());
        assertNull(banking.drawerDay(LocalDate.now()));
        BankingService.DrawerTotals totals =
                banking.drawerTotals(LocalDate.now());
        assertFalse(totals.dayMaintained());
        assertEquals(BigDecimal.ZERO.setScale(2), totals.beginBalance());
        assertEquals(BigDecimal.ZERO.setScale(2), totals.checks());
        assertEquals(BigDecimal.ZERO.setScale(2), totals.cash());
        assertEquals(BigDecimal.ZERO.setScale(2), totals.ending());
        Map<String, Object> prefs = banking.writerPrefs();
        assertEquals("", prefs.get("companyName"));
        assertEquals("", prefs.get("defaultBankAccountNumber"));
        assertThrows(ErrsException.NotFound.class,
                () -> banking.bankAccount(999_999));
    }

    // ---- check face helper -------------------------------------------------

    @Test
    void numberToWordsCheckFace() {
        assertEquals("Zero",
                BankingService.numberToWords(new BigDecimal("0.00")));
        assertEquals("One Dollar",
                BankingService.numberToWords(new BigDecimal("1.00")));
        assertEquals("One Hundred Three Dollars And 50/100",
                BankingService.numberToWords(new BigDecimal("103.50")));
        assertEquals("One Thousand Two Hundred Dollars",
                BankingService.numberToWords(new BigDecimal("1200.00")));
        assertEquals("Two Million Dollars",
                BankingService.numberToWords(new BigDecimal("2000000")));
        assertEquals("Minus One Dollar",
                BankingService.numberToWords(new BigDecimal("-1.00")));
    }

    // ---- bank accounts + types ---------------------------------------------

    @Test
    void bankAccountCrudSearchAndGuards() {
        long id = account("100", "First Bank", 1001L);
        BankingService.BankAccount loaded = banking.bankAccount(id);
        assertEquals("100", loaded.accountNumber());
        assertEquals("First Bank", loaded.bankName());
        assertEquals(1001L, loaded.startingCheckNumber());

        Map<String, String> dup = new LinkedHashMap<>();
        dup.put("accountNumber", "100");
        dup.put("bankName", "Other");
        assertThrows(ErrsException.Duplicate.class,
                () -> banking.saveBankAccount(dup, null));

        long secondId = account("200", "Second Bank", null);
        assertEquals(1,
                banking.bankAccounts("accountNumber", "100").size());
        assertEquals(1, banking.bankAccounts("bankName", "Second").size());
        assertEquals(2, banking.bankAccounts(null, null).size());

        // update path
        Map<String, String> edit = new LinkedHashMap<>();
        edit.put("accountNumber", "100");
        edit.put("bankName", "First Bank Renamed");
        banking.saveBankAccount(edit, id);
        assertEquals("First Bank Renamed",
                banking.bankAccount(id).bankName());

        // delete guard: transactions keep the account's history
        banking.saveTransaction(checkForm(id, "ACME Parts", "25.00"));
        assertThrows(ErrsException.State.class,
                () -> banking.deleteBankAccount(id));
        // unused account deletes cleanly
        banking.deleteBankAccount(secondId);
        assertEquals(1, banking.bankAccounts(null, null).size());

        // types
        banking.saveBankAccountType("Checking");
        assertEquals(List.of("Checking"), banking.bankAccountTypes());
        assertThrows(ErrsException.Duplicate.class,
                () -> banking.saveBankAccountType("Checking"));
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveBankAccountType("   "));
    }

    // ---- register: numbering, search, void/cleared, stubs ------------------

    @Test
    void registerNumberingSearchAndBalances() {
        long id = account("100", "First Bank", 1001L);
        // auto numbering: max(starting, used) + 1 (CheckNum() body
        // unrecoverable — documented service semantics)
        banking.saveTransaction(checkForm(id, "ACME Parts", "25.00"));
        assertEquals(1002L,
                banking.register(id, "all", null, null).get(0)
                        .transaction().checkNumber());
        long second = banking.saveTransaction(
                checkForm(id, "Beta Supply", "10.00"));
        assertEquals(1003L, banking.register(id, "all", null, null)
                .stream().filter(r -> r.transaction().transId() == second)
                .findFirst().orElseThrow().transaction().checkNumber());
        // duplicate explicit number
        Map<String, String> dup = checkForm(id, "Gamma", "5.00");
        dup.put("checkNumber", "1002");
        assertThrows(ErrsException.Duplicate.class,
                () -> banking.saveTransaction(dup));
        // payee memory feeds the writer combo
        assertTrue(banking.payees().containsAll(
                List.of("ACME Parts", "Beta Supply")));

        // running balance: deposits - payments over non-void rows
        List<BankingService.RegisterRow> rows =
                banking.register(id, "all", null, null);
        assertEquals(new BigDecimal("-35.00"), rows.get(1).balance());
        banking.setVoided(second, true);
        assertEquals(new BigDecimal("-25.00"),
                banking.register(id, "all", null, null).get(1).balance());

        // uncleared view + search domain
        assertEquals(2, banking.register(id, "uncleared", null, null).size());
        banking.setCleared(second, true);
        assertEquals(1, banking.register(id, "uncleared", null, null).size());
        assertEquals(1, banking.register(id, "all", "payee", "beta").size());
        assertEquals(1, banking.register(id, "all", "checkNumber",
                "1002").size());
        assertEquals(2, banking.register(id, "all", "memoKeyword", "")
                .size());
        assertThrows(ErrsException.Validation.class,
                () -> banking.register(id, "all", "nope", "x"));
        assertThrows(ErrsException.Validation.class,
                () -> banking.register(id, "all", "adjustmentType",
                        "Nope"));

        // stub lines persist per transaction (legacy tblCWStub)
        banking.saveStubLines(rows.get(0).transaction().transId(),
                List.of("line one", "line two"));
        assertEquals(List.of("line one", "line two"),
                banking.stubLines(rows.get(0).transaction().transId()));
        banking.saveStubLines(rows.get(0).transaction().transId(),
                List.of("only"));
        assertEquals(List.of("only"),
                banking.stubLines(rows.get(0).transaction().transId()));

        // print marking
        banking.markPrinted(List.of(rows.get(0).transaction().transId()));
        assertTrue(banking.transactions(id).stream()
                .anyMatch(t -> t.printed()));
    }

    @Test
    void registerValidation() {
        long id = account("100", "First Bank", null);
        Map<String, String> noPayee = checkForm(id, null, "5.00");
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveTransaction(noPayee));
        Map<String, String> zero = checkForm(id, "ACME", "0");
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveTransaction(zero));
        Map<String, String> badType = new LinkedHashMap<>();
        badType.put("bankAccountId", String.valueOf(id));
        badType.put("transType", "Nope");
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveTransaction(badType));
    }

    // ---- writer prefs + default account ------------------------------------

    @Test
    void writerPrefsAndDefaultAccount() throws Exception {
        long a = account("100", "First Bank", null);
        account("200", "Second Bank", null);
        // unset default resolves to the first account
        assertEquals(a, banking.defaultBankAccountId());

        Map<String, String> prefs = new LinkedHashMap<>();
        prefs.put("companyName", "Test Shop");
        prefs.put("street", "1 Bank St");
        prefs.put("cityStateZip", "Springfield IL");
        prefs.put("phoneNumber", "555-0100");
        prefs.put("defaultBankAccountNumber", "200");
        banking.saveWriterPrefs(prefs);
        Map<String, Object> loaded = banking.writerPrefs();
        assertEquals("Test Shop", loaded.get("companyName"));
        assertEquals("200", loaded.get("defaultBankAccountNumber"));
        Long preferred = banking.defaultBankAccountId();
        assertNotNull(preferred);
        assertEquals("200",
                banking.bankAccount(preferred).accountNumber());

        // unknown default is rejected; re-save updates the same row
        prefs.put("defaultBankAccountNumber", "999");
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveWriterPrefs(prefs));
        assertEquals(1, countPrefs());
    }

    private int countPrefs() throws Exception {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM check_writer_prefs WHERE"
                    + " shop_id = ?", rs -> rs.getLong(1), h.shopId());
            return n == null ? 0 : n.intValue();
        }
    }

    // ---- reconciliation -----------------------------------------------------

    @Test
    void reconControlExpressions() {
        long id = account("100", "First Bank", 1L);
        // uncleared check 100, uncleared deposit 250, cleared check 40,
        // voided check 60, voided uncleared deposit 70
        banking.saveTransaction(checkForm(id, "U Check", "100.00"));
        deposit(id, "U Deposit", "250.00");
        Map<String, String> cleared = checkForm(id, "C Check", "40.00");
        long clearedId = banking.saveTransaction(cleared);
        banking.setCleared(clearedId, true);
        long voidedCheck = banking.saveTransaction(
                checkForm(id, "V Check", "60.00"));
        banking.setVoided(voidedCheck, true);
        long voidedDeposit = deposit(id, "V Deposit", "70.00");
        banking.setVoided(voidedDeposit, true);

        BankingService.Recon recon = banking.recon(id,
                new BigDecimal("90.00"));
        // Checkbook Balance = DSum(Deposit - Payment) over non-void rows
        // = 250 - 100 - 40 = 110
        assertEquals(new BigDecimal("110.00"), recon.checkbookBalance());
        // Balance Difference = Checkbook - Bank Balance = 110 - 90 = 20
        assertEquals(new BigDecimal("20.00"), recon.balanceDifference());
        // UnCleared Amount = Uncleared Deposits - Uncleared Checks;
        // the legacy asymmetry: voided checks excluded, voided deposits
        // NOT excluded = 320 - 100 = 220
        assertEquals(new BigDecimal("220.00"), recon.unClearedAmount());
        assertEquals(new BigDecimal("-200.00"),
                recon.unresolvedDifference());
        assertEquals(1, recon.countUnclearedChecks());
        assertEquals(2, recon.countUnclearedDeposits());
    }

    private long deposit(long accountId, String memo, String amount) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bankAccountId", String.valueOf(accountId));
        form.put("transType", "Deposit");
        form.put("depositAmount", amount);
        form.put("memo", memo);
        return banking.saveTransaction(form);
    }

    // ---- deposits ------------------------------------------------------------

    @Test
    void depositLinksReceiptsAndGroups() throws Exception {
        long id = account("100", "First Bank", null);
        long cash = receipt("Cash", "10.00");
        long check = receipt("CHECK", "20.00");
        assertTrue(banking.unlinkedReceipts().stream()
                .anyMatch(r -> r.get("paymentId").equals(cash)));

        Map<String, String> form = new LinkedHashMap<>();
        form.put("bankAccountId", String.valueOf(id));
        form.put("memo", "Morning deposit");
        long transId = banking.saveDeposit(form, List.of(cash, check));

        BankingService.CheckTransaction tx = banking.transaction(transId);
        assertEquals("Deposit", tx.transType());
        assertEquals(new BigDecimal("30.00"), tx.depositAmount());
        assertEquals(2, banking.depositDetail(transId).size());
        Map<String, BigDecimal> totals =
                banking.depositTotalsByMethod(transId);
        assertEquals(new BigDecimal("10.00"), totals.get("Cash"));
        assertEquals(new BigDecimal("20.00"), totals.get("CHECK"));
        assertFalse(banking.unlinkedReceipts().stream().anyMatch(
                r -> r.get("paymentId").equals(cash)));

        // relink rejected; empty selection rejected; unknown receipt 404
        assertThrows(ErrsException.Duplicate.class,
                () -> banking.saveDeposit(form, List.of(cash)));
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveDeposit(form, List.of()));
        assertThrows(ErrsException.NotFound.class,
                () -> banking.saveDeposit(form, List.of(999_999L)));
        // deposit view rejects a check transaction
        long checkId = banking.saveTransaction(
                checkForm(id, "ACME", "5.00"));
        assertThrows(ErrsException.State.class,
                () -> banking.depositDetail(checkId));
    }

    // ---- cash drawer ----------------------------------------------------------

    @Test
    void cashDrawerDayAndTotals() throws Exception {
        LocalDate day = TestEnv.dbToday();
        // frmCashBegin prompt state: day not maintained
        assertNull(banking.drawerDay(day));
        assertTrue(banking.useCashDraw());

        banking.saveDrawerDay(day, new BigDecimal("500.00"));
        assertEquals(new BigDecimal("500.00"),
                banking.drawerDay(day).beginningBalance());
        // re-open updates the same day (uq_cash_drawer_day)
        banking.saveDrawerDay(day, new BigDecimal("600.00"));
        assertEquals(new BigDecimal("600.00"),
                banking.drawerDay(day).beginningBalance());
        assertThrows(ErrsException.Validation.class,
                () -> banking.saveDrawerDay(day, new BigDecimal("-1")));

        receipt("CHECK", "30.00");
        receipt("Cash", "20.00");
        BankingService.DrawerTotals totals =
                banking.drawerTotals(day);
        assertTrue(totals.dayMaintained());
        assertEquals(new BigDecimal("600.00"), totals.beginBalance());
        assertEquals(new BigDecimal("30.00"), totals.checks());
        assertEquals(new BigDecimal("20.00"), totals.cash());
        assertEquals(new BigDecimal("650.00"), totals.ending());

        // frmCashDate range
        LocalDate other = day.plusDays(1);
        banking.saveDrawerDay(other, new BigDecimal("10.00"));
        assertEquals(2, banking.drawerRange(day, other).size());
        assertEquals(1, banking.drawerRange(day, day).size());
        assertThrows(ErrsException.Validation.class,
                () -> banking.drawerRange(other, day));

        // legacy "Use Cash Draw" pref
        banking.setUseCashDraw(false);
        assertFalse(banking.useCashDraw());
        banking.setUseCashDraw(true);
        assertTrue(banking.useCashDraw());
    }

    // ---- pay types -------------------------------------------------------------

    @Test
    void payTypeCrudAndGuards() {
        Map<String, String> regular = new LinkedHashMap<>();
        regular.put("payDesc", "Regular");
        regular.put("shortName", "Reg");
        long regularId = banking.savePayType(regular, null);

        Map<String, String> dup = new LinkedHashMap<>();
        dup.put("payDesc", "Regular");
        assertThrows(ErrsException.Duplicate.class,
                () -> banking.savePayType(dup, null));
        Map<String, String> longDesc = new LinkedHashMap<>();
        longDesc.put("payDesc", "X".repeat(21));
        assertThrows(ErrsException.Validation.class,
                () -> banking.savePayType(longDesc, null));
        Map<String, String> badAcct = new LinkedHashMap<>();
        badAcct.put("payDesc", "Ot");
        badAcct.put("defaultExpAcct", "999999");
        assertThrows(ErrsException.Validation.class,
                () -> banking.savePayType(badAcct, null));

        // OT self-reference guard ("Are you sure want to delete this
        // Payroll Type?-" corpus ~79530)
        Map<String, String> ot = new LinkedHashMap<>();
        ot.put("payDesc", "Overtime");
        ot.put("otEnabled", "true");
        ot.put("otPayTypeId", String.valueOf(regularId));
        long otId = banking.savePayType(ot, null);
        assertThrows(ErrsException.State.class,
                () -> banking.deletePayType(regularId));
        banking.deletePayType(otId);
        banking.deletePayType(regularId);
        assertTrue(banking.payTypes().isEmpty());
    }
}

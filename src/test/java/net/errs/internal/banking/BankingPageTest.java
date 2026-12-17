package net.errs.internal.banking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * CONVENTIONS §1/§4 page-skeleton coverage for the banking lane: every
 * route renders, empty states carry their legacy prompts, populated
 * flows render through Thymeleaf, and the statusbar fragment survives
 * on every desktop page. Fixtures are marker-scoped and deleted in
 * @AfterEach — nothing asserts against ambient dev data beyond the
 * shop-363 anchor the dev profile itself requires.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class BankingPageTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    DataSource ds;

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE sl FROM check_stub_lines sl"
                    + " JOIN check_transactions t"
                    + " ON t.trans_id = sl.trans_id WHERE"
                    + " t.shop_id = 363 AND t.payee LIKE 'PBT%'");
            EngineDb.exec(c, "DELETE dl FROM deposit_links dl"
                    + " JOIN check_transactions t"
                    + " ON t.trans_id = dl.trans_id WHERE"
                    + " t.shop_id = 363 AND t.payee LIKE 'PBT%'");
            EngineDb.exec(c, "DELETE dl FROM deposit_links dl"
                    + " JOIN customer_payments p"
                    + " ON p.customer_payment_id = dl.customer_payment_id"
                    + " WHERE p.shop_id = 363"
                    + " AND p.reference LIKE 'PBT%'");
            EngineDb.exec(c, "DELETE FROM check_transactions WHERE"
                    + " shop_id = 363 AND (payee LIKE 'PBT%'"
                    + " OR memo LIKE 'PBT%')");
            EngineDb.exec(c, "DELETE FROM customer_payments WHERE"
                    + " shop_id = 363 AND reference LIKE 'PBT%'");
            EngineDb.exec(c, "DELETE FROM check_payees WHERE shop_id = 363"
                    + " AND payee_name LIKE 'PBT%'");
            EngineDb.exec(c, "DELETE FROM bank_accounts WHERE shop_id = 363"
                    + " AND account_number LIKE 'PBT%'");
            EngineDb.exec(c, "DELETE FROM pay_types WHERE shop_id = 363"
                    + " AND pay_desc LIKE 'PBT%'");
        }
    }

    /** Delete every shop-363 banking fixture row, any marker. */
    private void clearBankingFixtures() throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM check_stub_lines"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM deposit_links"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM check_transactions"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM customer_payments"
                    + " WHERE shop_id = 363 AND reference LIKE 'PB%'");
            EngineDb.exec(c, "DELETE FROM check_payees"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM bank_accounts"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM bank_account_types"
                    + " WHERE shop_id = 363");
            // 0024 parity backfill: employees.pay_type_id points at
            // the shop pay types and fk_employee_pay_type blocks the
            // wipe — null the references first (scope: exactly the
            // shop's pay_types being deleted; out-of-scope references
            // stay). The caller snapshots and restores both sides.
            EngineDb.exec(c, "UPDATE employees SET pay_type_id = NULL"
                    + " WHERE pay_type_id IN (SELECT pay_type_id"
                    + " FROM pay_types WHERE shop_id = 363)");
            EngineDb.exec(c, "DELETE FROM pay_types"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM cash_drawer_days"
                    + " WHERE shop_id = 363");
            EngineDb.exec(c, "DELETE FROM check_writer_prefs"
                    + " WHERE shop_id = 363");
        }
    }

    /** Column list shared by the ambient pay_types snapshot and
     *  restore (physical column order of pay_types). */
    private static final String PAY_TYPE_COLUMNS = "pay_type_id, shop_id,"
            + " pay_desc, short_name, frequency, hours_per_unit,"
            + " sys_pay_type, w2_box_code, ot_enabled, ot_quantity,"
            + " ot_rate, ot_pay_type_id, default_exp_acct, created_at,"
            + " updated_at";

    /** Full ambient pay_types rows for shop 363 (0024 import parity
     *  data; restore material for the empty-state wipe). */
    private List<Object[]> payTypeSnapshot() throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c, "SELECT " + PAY_TYPE_COLUMNS
                    + " FROM pay_types WHERE shop_id = 363"
                    + " ORDER BY pay_type_id",
                    BankingPageTest::rowValues);
        }
    }

    /** Ambient employees.pay_type_id references (employee_id,
     *  pay_type_id) for restore after the wipe nulls them. */
    private List<Object[]> employeePayTypeRefSnapshot() throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c, "SELECT employee_id, pay_type_id"
                    + " FROM employees WHERE pay_type_id IS NOT NULL"
                    + " ORDER BY employee_id", BankingPageTest::rowValues);
        }
    }

    /** Put the ambient pay types and employee references back exactly
     *  (rows first — fk_employee_pay_type needs the parents). */
    private void restoreAmbientPayTypes(List<Object[]> rows,
            List<Object[]> refs) throws Exception {
        try (Connection c = ds.getConnection()) {
            for (Object[] row : rows) {
                EngineDb.exec(c, "INSERT INTO pay_types ("
                        + PAY_TYPE_COLUMNS + ") VALUES"
                        + " (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                        + " ?, ?, ?)", row);
            }
            for (Object[] ref : refs) {
                EngineDb.exec(c, "UPDATE employees SET pay_type_id = ?"
                        + " WHERE employee_id = ?", ref[1], ref[0]);
            }
        }
    }

    /** Whole-row value snapshot (generic pass-through columns). */
    private static Object[] rowValues(ResultSet rs) throws SQLException {
        int columns = rs.getMetaData().getColumnCount();
        Object[] row = new Object[columns];
        for (int i = 1; i <= columns; i++) {
            row[i - 1] = rs.getObject(i);
        }
        return row;
    }

    private long accountId(String number) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT bank_account_id FROM bank_accounts WHERE"
                    + " shop_id = 363 AND account_number = ?"
                    + " ORDER BY bank_account_id DESC",
                    rs -> rs.getLong(1), number);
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

    private long receiptId() throws Exception {
        try (Connection c = ds.getConnection()) {
            // customers is a shared table (no shop_id); any existing
            // customer anchors the receipt fixture, deleted afterwards.
            Long customer = EngineDb.querySingle(c,
                    "SELECT MIN(customer_id) FROM customers",
                    rs -> rs.getLong(1));
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (363, ?, 'receipt', 'Cash', 7.00,"
                    + " NOW(6), 'PBT-RECEIPT')", customer);
        }
    }

    @Test
    void emptyStatesRenderWithStatusbarAndLegacyPrompts() throws Exception {
        // The banking tables belong to this lane exclusively: clear
        // every fixture row (any marker) first so the empty-state
        // assertions are deterministic, never ambient-dependent.
        // The pay_types wipe is FK-referenced by the 0024 employee
        // parity backfill (ambient legacy imports), so snapshot both
        // sides and restore in finally — the shared dev DB persists
        // and the test must not corrupt the ambient rows.
        List<Object[]> payTypes = payTypeSnapshot();
        List<Object[]> payTypeRefs = employeePayTypeRefSnapshot();
        try {
            clearBankingFixtures();
            String[][] pages = {
                {"/accounting/banking/accounts", "No bank accounts"},
                {"/accounting/banking/accounts/new", "Account number"},
                {"/accounting/banking/register", "No bank"},
                {"/accounting/banking/recon", "No bank"},
                {"/accounting/banking/deposit", "No bank"},
                {"/accounting/banking/drawer",
                        "beginning balance of the Cash Drawer"},
                {"/accounting/banking/pay-types", "No pay types"},
                {"/accounting/banking/pay-types/quick-list", "No pay types"},
            };
            for (String[] page : pages) {
                String html = mvc.perform(get(page[0]))
                        .andExpect(status().isOk()).andReturn()
                        .getResponse().getContentAsString();
                assertTrue(html.contains(page[1]),
                        page[0] + " must contain '" + page[1] + "'");
                assertTrue(html.contains("a2k-statusbar"),
                        page[0] + " must render the statusbar fragment");
            }
        } finally {
            restoreAmbientPayTypes(payTypes, payTypeRefs);
        }
    }

    @Test
    void populatedFlowsRender() throws Exception {
        // frmBankAccounts: create + list + edit + print
        mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBT-100")
                .param("bankName", "Page Test Bank")
                .param("startingCheckNumber", "500"))
                .andExpect(status().isFound());
        long account = accountId("PBT-100");

        String list = mvc.perform(get("/accounting/banking/accounts"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(list.contains("PBT-100"));
        assertTrue(list.contains("Page Test Bank"));
        mvc.perform(get("/accounting/banking/accounts/" + account))
                .andExpect(status().isOk());
        mvc.perform(get("/accounting/banking/print/accounts")
                .param("mode", "all").param("title1", "PBT Titles"))
                .andExpect(status().isOk())
                .andExpect(result -> assertTrue(result
                        .getResponse().getContentAsString()
                        .contains("PBT-100")));

        // frmCheckWriter: write a check, search, stub, print
        mvc.perform(post("/accounting/banking/register/transactions")
                .param("bankAccountId", String.valueOf(account))
                .param("transType", "Check")
                .param("payee", "PBT Payee")
                .param("paymentAmount", "12.50")
                .param("memo", "PBT memo"))
                .andExpect(status().isFound());
        long trans = transId("PBT Payee");

        String register = mvc.perform(
                get("/accounting/banking/register")
                        .param("account", String.valueOf(account)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(register.contains("PBT Payee"));
        assertTrue(register.contains("PBT memo"));
        mvc.perform(get("/accounting/banking/register")
                .param("account", String.valueOf(account))
                .param("searchType", "payee")
                .param("searchText", "PBT"))
                .andExpect(status().isOk());
        // frmCWStubDetail
        mvc.perform(post("/accounting/banking/register/transactions/"
                + trans + "/stub")
                .param("line1", "PBT stub line"))
                .andExpect(status().isFound());
        String stub = mvc.perform(get("/accounting/banking/register/"
                + "transactions/" + trans + "/stub"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(stub.contains("PBT stub line"));
        // prints: register / current check
        mvc.perform(get("/accounting/banking/register/print")
                .param("account", String.valueOf(account))
                .param("mode", "register"))
                .andExpect(status().isOk());
        String check = mvc.perform(get("/accounting/banking/print/check/"
                + trans))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(check.contains("PBT Payee"));
        assertTrue(check.contains("Twelve Dollars And 50/100"));

        // frmDeposit: link a receipt, view detail + print
        long receipt = receiptId();
        mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(account))
                .param("payment", String.valueOf(receipt))
                .param("memo", "PBT deposit"))
                .andExpect(status().isFound());
        String deposit = mvc.perform(get("/accounting/banking/deposit/"
                + depositIdForReceipt(receipt)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(deposit.contains("Deposit Detail Information"));
        mvc.perform(get("/accounting/banking/print/deposit/"
                + depositIdForReceipt(receipt)))
                .andExpect(status().isOk());

        // frmCheckReconciliation
        String recon = mvc.perform(get("/accounting/banking/recon")
                .param("account", String.valueOf(account))
                .param("bankBalance", "5.00"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(recon.contains("Balance Difference"));
        assertTrue(recon.contains("Unresolved Difference"));

        // frmCashBegin / frmCashDrawToday / print
        mvc.perform(post("/accounting/banking/drawer/day")
                .param("cashDate", TestEnv.dbToday().toString())
                .param("beginningBalance", "50.00"))
                .andExpect(status().isFound());
        String drawer = mvc.perform(get("/accounting/banking/drawer"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(drawer.contains("Day Ending Cash Draw Balance"));
        mvc.perform(get("/accounting/banking/print/drawer"))
                .andExpect(status().isOk());
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM cash_drawer_days WHERE shop_id"
                    + " = 363 AND cash_date = ?",
                    TestEnv.dbToday());
        }

        // frmPRPayType maintenance renders
        mvc.perform(post("/accounting/banking/pay-types")
                .param("payDesc", "PBT-Regular"))
                .andExpect(status().isFound());
        String payTypes = mvc.perform(get("/accounting/banking/pay-types"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(payTypes.contains("PBT-Regular"));
        assertTrue(payTypeId("PBT-Regular") > 0);
        mvc.perform(get("/accounting/banking/pay-types/quick-list"))
                .andExpect(status().isOk());
    }

    /** Repeated same-name checkboxes (frmDeposit receipt picker,
     *  frmCheckPrintDialog Print Marked) must bind EVERY submitted
     *  value, not the collapsed single value of a Map<String,String>
     *  parameter binding. */
    @Test
    void multiSelectCheckboxFormsBindEveryValue() throws Exception {
        mvc.perform(post("/accounting/banking/accounts")
                .param("accountNumber", "PBT-MS")
                .param("bankName", "Multi Select Bank"))
                .andExpect(status().isFound());
        long account = accountId("PBT-MS");
        long r1 = receiptNamed("PBT-MS-R1");
        long r2 = receiptNamed("PBT-MS-R2");
        mvc.perform(post("/accounting/banking/deposit")
                .param("bankAccountId", String.valueOf(account))
                .param("payment", String.valueOf(r1))
                .param("payment", String.valueOf(r2))
                .param("memo", "PBT multi deposit"))
                .andExpect(status().isFound());
        long deposit = depositIdByMemo("PBT multi deposit");
        assertEquals(2L, countOf("SELECT COUNT(*) FROM deposit_links"
                + " WHERE shop_id = 363 AND trans_id = " + deposit));
        assertEquals(0, new BigDecimal("14.00").compareTo(moneyOf(
                "SELECT deposit_amount FROM check_transactions"
                + " WHERE shop_id = 363 AND trans_id = " + deposit)));

        // Print Marked Checks: both marked checks print.
        mvc.perform(post("/accounting/banking/register/transactions")
                .param("bankAccountId", String.valueOf(account))
                .param("transType", "Check")
                .param("payee", "PBT MS A")
                .param("paymentAmount", "1.00"))
                .andExpect(status().isFound());
        mvc.perform(post("/accounting/banking/register/transactions")
                .param("bankAccountId", String.valueOf(account))
                .param("transType", "Check")
                .param("payee", "PBT MS B")
                .param("paymentAmount", "2.00"))
                .andExpect(status().isFound());
        long ta = transId("PBT MS A");
        long tb = transId("PBT MS B");
        mvc.perform(post("/accounting/banking/register/print-marked")
                .param("trans", String.valueOf(ta))
                .param("trans", String.valueOf(tb))
                .param("bankAccountId", String.valueOf(account)))
                .andExpect(status().isFound());
        assertEquals(2L, countOf("SELECT COUNT(*) FROM check_transactions"
                + " WHERE shop_id = 363 AND trans_id IN (" + ta + ","
                + tb + ") AND printed = TRUE"));
    }

    private long receiptNamed(String ref) throws Exception {
        try (Connection c = ds.getConnection()) {
            Long customer = EngineDb.querySingle(c,
                    "SELECT MIN(customer_id) FROM customers",
                    rs -> rs.getLong(1));
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (363, ?, 'receipt', 'Cash', 7.00,"
                    + " NOW(6), ?)", customer, ref);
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

    private long countOf(String sql) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c, sql, rs -> rs.getLong(1));
        }
    }

    private BigDecimal moneyOf(String sql) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c, sql, rs -> rs.getBigDecimal(1));
        }
    }

    private long depositIdForReceipt(long receipt) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT l.trans_id FROM deposit_links l WHERE"
                    + " l.shop_id = 363 AND l.customer_payment_id = ?",
                    rs -> rs.getLong(1), receipt);
        }
    }
}

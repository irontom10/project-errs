package net.errs.internal.reports.banking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** The banking report family executes against the real 0022 tables:
 *  default (possibly empty) runs stay consistent, and planted
 *  fixtures surface through the windowed Balance, deposit receipt
 *  counts, drawer totals and account listing. Marker-scoped fixtures,
 *  deleted afterwards — nothing asserts against ambient data. */
@SpringBootTest
@ActiveProfiles("dev")
class BankingReportsTest {

    @Autowired
    List<ReportFamily> families;

    @Autowired
    DataSource ds;

    private long shopId;
    private long accountId;

    @BeforeEach
    void setUp() throws Exception {
        shopId = 363;
        try (Connection c = ds.getConnection()) {
            accountId = EngineDb.insertReturnKey(c,
                    "INSERT INTO bank_accounts (shop_id, account_number,"
                    + " bank_name, starting_check_number) VALUES"
                    + " (?, 'BRT-100', 'Report Test Bank', 1)",
                    shopId);
        }
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE sl FROM check_stub_lines sl"
                    + " JOIN check_transactions t"
                    + " ON t.trans_id = sl.trans_id WHERE"
                    + " t.shop_id = ? AND t.payee LIKE 'BRT%'", shopId);
            EngineDb.exec(c, "DELETE dl FROM deposit_links dl"
                    + " JOIN check_transactions t"
                    + " ON t.trans_id = dl.trans_id WHERE"
                    + " t.shop_id = ? AND t.memo LIKE 'BRT%'", shopId);
            EngineDb.exec(c, "DELETE dl FROM deposit_links dl"
                    + " JOIN customer_payments p"
                    + " ON p.customer_payment_id = dl.customer_payment_id"
                    + " WHERE p.shop_id = ? AND p.reference LIKE 'BRT%'",
                    shopId);
            EngineDb.exec(c, "DELETE FROM check_transactions WHERE"
                    + " shop_id = ? AND (payee LIKE 'BRT%'"
                    + " OR memo LIKE 'BRT%')", shopId);
            EngineDb.exec(c, "DELETE FROM customer_payments WHERE"
                    + " shop_id = ? AND reference LIKE 'BRT%'", shopId);
            EngineDb.exec(c, "DELETE FROM cash_drawer_days WHERE"
                    + " shop_id = ? AND cash_date = ?",
                    shopId, TestEnv.dbToday());
            EngineDb.exec(c, "DELETE FROM bank_accounts WHERE shop_id = ?"
                    + " AND account_number = 'BRT-100'", shopId);
        }
    }

    private ReportFamily family(String id) {
        return families.stream()
                .filter(f -> f.reportId().equals(id))
                .findFirst().orElseThrow();
    }

    private ReportService.ReportParams defaults() {
        return new ReportService.ReportParams(null, null, Map.of(),
                0, 500, "", "asc");
    }

    @Test
    void bankingFamiliesExecuteOnEmptyAndPlantedData() throws Exception {
        // plant: one check, one deposit (linked receipt), one drawer
        // day + a Cash tender row, all anchored to ONE DB-clock date.
        // The dev JDBC session pins the host timezone
        // (connectionTimeZone=LOCAL&forceConnectionTimeZoneToSession)
        // while TestEnv.dbToday() reads the container's CURDATE(): a
        // NOW(6) tender and a CURDATE() drawer day disagree on the
        // date between 19:00 and midnight host time, dropping the
        // planted tender out of the drawer bucket's DATE(received_at)
        // = cash_date window.
        LocalDate fixtureDay = TestEnv.dbToday();
        long todayReceipt;
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO check_transactions (shop_id,"
                    + " bank_account_id, trans_type, check_number,"
                    + " check_date, payee, payment_amount,"
                    + " deposit_amount) VALUES (?, ?, 'Check', 1, ?,"
                    + " 'BRT Payee', 25.00, 0)",
                    shopId, accountId, fixtureDay);
            todayReceipt = EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id,"
                    + " customer_id, payment_kind, payment_method,"
                    + " amount, received_at, reference) VALUES (?, ?,"
                    + " 'receipt', 'Cash', 10.00, ?, 'BRT-REC')",
                    shopId, EngineDb.querySingle(c,
                            "SELECT MIN(customer_id) FROM customers",
                            rs -> rs.getLong(1)),
                    fixtureDay.atTime(12, 0));
            long depositTrans = EngineDb.insertReturnKey(c,
                    "INSERT INTO check_transactions (shop_id,"
                    + " bank_account_id, trans_type, check_number,"
                    + " check_date, payee, payment_amount,"
                    + " deposit_amount, memo) VALUES (?, ?,"
                    + " 'Deposit', 0, ?, NULL, 0, 10.00, 'BRT deposit')",
                    shopId, accountId, fixtureDay);
            EngineDb.exec(c, "INSERT INTO deposit_links (shop_id,"
                    + " trans_id, customer_payment_id) VALUES (?, ?, ?)",
                    shopId, depositTrans, todayReceipt);
            EngineDb.exec(c, "INSERT INTO cash_drawer_days (shop_id,"
                    + " cash_date, beginning_balance) VALUES (?, ?, 50.00)",
                    shopId, fixtureDay);
        }

        // 1. register: planted check surfaces with the legacy windowed
        //    Balance (deposit - payment over non-void rows)
        ReportService.ReportResult register =
                family("banking-check-register").execute(defaults());
        assertEquals(register.totalCount(), register.rows().size(),
                "count matches rows on the default page");
        Map<String, Object> planted = register.rows().stream()
                .filter(r -> "BRT Payee".equals(r.get("payee")))
                .findFirst().orElseThrow();
        assertEquals(0, ((BigDecimal) planted.get("payment"))
                .compareTo(new BigDecimal("25.00")));
        assertNotNull(planted.get("balance"),
                "windowed Balance computed");

        // 2. deposits: the planted deposit carries its receipt count
        ReportService.ReportResult deposits =
                family("banking-deposit").execute(defaults());
        Map<String, Object> dep = deposits.rows().stream()
                .filter(r -> "BRT deposit".equals(r.get("memo")))
                .findFirst().orElseThrow();
        assertEquals(1L, ((Number) dep.get("receiptCount")).longValue(),
                "deposit_links count reaches the report");

        // 3. cash drawer: begin + today's Cash tender = ending
        ReportService.ReportResult drawer =
                family("banking-cash-draw").execute(defaults());
        Map<String, Object> day = drawer.rows().stream()
                .filter(r -> fixtureDay.toString()
                        .equals(String.valueOf(r.get("cashDate"))))
                .findFirst().orElseThrow();
        assertEquals(0, ((BigDecimal) day.get("beginBalance"))
                .compareTo(new BigDecimal("50.00")));
        // ambient receipt tenders share the day bucket: assert the
        // planted receipt is inside and the ending is the legacy sum
        BigDecimal checks = (BigDecimal) day.get("checks");
        BigDecimal cash = (BigDecimal) day.get("cash");
        BigDecimal begin = (BigDecimal) day.get("beginBalance");
        BigDecimal ending = (BigDecimal) day.get("ending");
        assertTrue(cash.compareTo(new BigDecimal("10.00")) >= 0,
                "planted Cash tender is inside the bucket");
        assertEquals(0, ending.compareTo(
                begin.add(checks).add(cash)),
                "ending = BeginBalance + Checks + Cash");

        // 4. bank accounts: filter excludes, default lists
        ReportService.ReportResult accounts =
                family("banking-bank-accounts").execute(new ReportService
                        .ReportParams(null, null,
                                Map.of("accountType", "nope"),
                                0, 500, "", "asc"));
        assertTrue(accounts.rows().stream().noneMatch(
                r -> "BRT-100".equals(r.get("accountNumber"))),
                "type filter excludes the planted account");
        ReportService.ReportResult all =
                family("banking-bank-accounts").execute(defaults());
        assertTrue(all.rows().stream().anyMatch(
                r -> "BRT-100".equals(r.get("accountNumber"))),
                "planted account lists");

        // 5. malformed filter is a 400 at the family edge
        assertThrows(ErrsException.Validation.class,
                () -> family("banking-check-register").execute(
                        new ReportService.ReportParams(null, null,
                                Map.of("account", "not-a-number"),
                                0, 10, "", "asc")));

        // 6. date range keeps the SQL portable and consistent
        ReportService.ReportResult ranged =
                family("banking-cash-draw").execute(
                        new ReportService.ReportParams(
                                fixtureDay, fixtureDay,
                                Map.of(), 0, 10, "", "asc"));
        assertEquals(ranged.totalCount(), ranged.rows().size());
        assertTrue(ranged.totalCount() >= 1);
    }
}

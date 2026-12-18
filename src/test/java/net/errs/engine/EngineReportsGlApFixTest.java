package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.ap.ApPaymentsReport;
import net.errs.internal.reports.ap.ApPurchaseOrderReport;
import net.errs.internal.reports.ap.ApPurchasesDrReport;
import net.errs.internal.reports.ap.BankAccountsReport;
import net.errs.internal.reports.ap.DepositReport;
import net.errs.internal.reports.gl.GlBalanceSheetReport;
import net.errs.internal.reports.gl.GlChartOfAccountsReport;
import net.errs.internal.reports.gl.GlGeneralJournalReport;
import net.errs.internal.reports.gl.GlGeneralLedgerReport;
import net.errs.internal.reports.gl.GlIncomeStatementReport;
import net.errs.internal.reports.gl.GlTransactionDetailsReport;
import net.errs.internal.reports.gl.GlTransactionSummaryReport;
import net.errs.internal.reports.system.AppointmentReport;
import net.errs.internal.reports.system.GlSourcesOfFundsReport;
import net.errs.internal.reports.system.CashDrawReport;
import net.errs.internal.reports.system.CheckPrintReport;
import net.errs.internal.reports.system.CheckRegisterReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * AP + GL + System report families broken by the live HTTP audit
 * (14 families): every family executes against a FRESH disposable shop
 * seeded with an exact fixture set. Root causes covered:
 * <ul>
 *   <li>NPE from {@code List.of(...)} on null from/to (default request)
 *       — 13 families returned HTTP 500 with empty body;</li>
 *   <li>count/page placeholder mismatch ("Parameter index out of
 *       range") — gl-balance-sheet, gl-income-statement,
 *       gl-txn-summary;</li>
 *   <li>schema drift — ap-po referenced {@code po.po_number} (real
 *       column {@code purchase_order_number}) and summed a nonexistent
 *       {@code purchase_order_lines.line_total}.</li>
 * </ul>
 * Row counts are exact (which also proves shop isolation: fixture rows
 * live only in this test's shop). Fixture dates derive from the DB
 * clock ({@link TestEnv#dbToday()}/{@link TestEnv#dbNow()}): the DB
 * container runs UTC while the host runs EST, so day-boundary logic is
 * anchored to server time, never {@code LocalDate.now()}.
 */
class EngineReportsGlApFixTest {

    private final javax.sql.DataSource ds = TestEnv.dataSource();

    private TestEnv.Env env;
    private ReportService reports;
    private String suffix;

    private ApPaymentsReport apPayments;
    private ApPurchaseOrderReport apPo;
    private ApPurchasesDrReport apPurchases;
    private DepositReport deposit;
    private CheckPrintReport checkPrint;
    private CheckRegisterReport checkRegister;
    private CashDrawReport cashDraw;
    private AppointmentReport appointments;
    private GlBalanceSheetReport glBalanceSheet;
    private GlGeneralJournalReport glGeneralJournal;
    private GlGeneralLedgerReport glGeneralLedger;
    private GlIncomeStatementReport glIncomeStatement;
    private GlTransactionDetailsReport glTxnDetails;
    private GlTransactionSummaryReport glTxnSummary;
    private GlSourcesOfFundsReport glSources;
    private GlChartOfAccountsReport glChart;
    private BankAccountsReport bankAccounts;

    private long vendor2Id;
    private long employeeId;
    private long vp1Id, vp2Id, vp3Id, vp4Id;
    private long bill1Id, bill2Id;
    private long po1Id, po2Id, po3Id;
    private long appt1Id, appt2Id;
    private long je1Id, je2Id, je3Id;
    private long acct1000, acct3020, acct5000;
    private String vendorName, vendor2Name, customerName;

    @BeforeEach
    void seed() throws Exception {
        env = TestEnv.newEnv();
        TestEnv.Handles h = env.handles();
        ShopContext shop = new ShopContext(ds, h.shopId());
        reports = new ReportService(new EngineHolder(ds, shop,
                new StandardEnvironment(), "ALLOW", "ON_GROSS"));
        suffix = UUID.randomUUID().toString().substring(0, 8);

        apPayments = new ApPaymentsReport(reports);
        apPo = new ApPurchaseOrderReport(reports);
        apPurchases = new ApPurchasesDrReport(reports);
        deposit = new DepositReport(reports);
        checkPrint = new CheckPrintReport(reports);
        checkRegister = new CheckRegisterReport(reports);
        cashDraw = new CashDrawReport(reports);
        appointments = new AppointmentReport(reports);
        glBalanceSheet = new GlBalanceSheetReport(reports);
        glGeneralJournal = new GlGeneralJournalReport(reports);
        glGeneralLedger = new GlGeneralLedgerReport(reports);
        glIncomeStatement = new GlIncomeStatementReport(reports);
        glTxnDetails = new GlTransactionDetailsReport(reports);
        glTxnSummary = new GlTransactionSummaryReport(reports);
        glSources = new GlSourcesOfFundsReport(reports);
        glChart = new GlChartOfAccountsReport(reports);
        bankAccounts = new BankAccountsReport(reports);

        vendor2Name = "TEST VENDOR2 " + suffix;
        LocalDate today = TestEnv.dbToday();
        LocalDateTime now = TestEnv.dbNow();

        try (Connection c = ds.getConnection()) {
            // TestEnv seeds the vendor/customer with its OWN random
            // suffix: read back the real names instead of rebuilding.
            vendorName = EngineDb.querySingle(c,
                    "SELECT name FROM vendors WHERE vendor_id = ?",
                    rs -> rs.getString(1), h.vendorId());
            customerName = EngineDb.querySingle(c,
                    "SELECT company_name FROM customers WHERE customer_id = ?",
                    rs -> rs.getString(1), h.customerId());
            vendor2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendors (vendor_code, name)"
                    + " VALUES (?, ?)", "VEND2-" + suffix, vendor2Name);
            employeeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO employees (first_name, last_name)"
                    + " VALUES ('Test', 'Employee')");

            // Vendor payments: CHECK today (vp1), CASH 10d ago (vp2),
            // DEBIT today (vp3), CHECK today on vendor 2 (vp4).
            vp1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_payments (shop_id, vendor_id,"
                    + " amount, paid_at, payment_method, reference)"
                    + " VALUES (?, ?, 35.00, ?, 'CHECK', ?)",
                    h.shopId(), h.vendorId(),
                    java.sql.Timestamp.valueOf(now), "VPAY1-" + suffix);
            vp2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_payments (shop_id, vendor_id,"
                    + " amount, paid_at, payment_method)"
                    + " VALUES (?, ?, 20.00, ?, 'CASH')",
                    h.shopId(), h.vendorId(),
                    java.sql.Timestamp.valueOf(now.minusDays(10)));
            vp3Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_payments (shop_id, vendor_id,"
                    + " amount, paid_at, payment_method)"
                    + " VALUES (?, ?, 15.00, ?, 'DEBIT')",
                    h.shopId(), h.vendorId(),
                    java.sql.Timestamp.valueOf(now));
            vp4Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_payments (shop_id, vendor_id,"
                    + " amount, paid_at, payment_method, reference)"
                    + " VALUES (?, ?, 10.00, ?, 'CHECK', ?)",
                    h.shopId(), vendor2Id,
                    java.sql.Timestamp.valueOf(now), "VPAY4-" + suffix);

            // Vendor bills: bill1 today on vendor 1, bill2 40d ago on
            // vendor 2.
            bill1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_bills (shop_id, vendor_id,"
                    + " vendor_invoice_number, bill_date, status,"
                    + " subtotal, tax_amount, total_amount)"
                    + " VALUES (?, ?, ?, ?, 'posted', 100.00, 8.25,"
                    + " 108.25)", h.shopId(), h.vendorId(),
                    "BILL1-" + suffix, today);
            bill2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_bills (shop_id, vendor_id,"
                    + " vendor_invoice_number, bill_date, status,"
                    + " subtotal, tax_amount, total_amount)"
                    + " VALUES (?, ?, ?, ?, 'posted', 40.00, 3.30,"
                    + " 43.30)", h.shopId(), vendor2Id,
                    "BILL2-" + suffix, today.minusDays(40));

            // Purchase orders: po1 today (2 lines, vendor 1), po2 40d
            // ago (1 line, vendor 2), po3 today with NO lines (vendor
            // 1, zero total edge case).
            po1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO purchase_orders (shop_id, vendor_id,"
                    + " purchase_order_number, status, ordered_at,"
                    + " expected_at) VALUES (?, ?, ?, 'ordered', ?, ?)",
                    h.shopId(), h.vendorId(), "TPO1-" + suffix,
                    java.sql.Timestamp.valueOf(now),
                    java.sql.Timestamp.valueOf(now));
            EngineDb.exec(c,
                    "INSERT INTO purchase_order_lines (purchase_order_id,"
                    + " line_number, description, quantity_ordered,"
                    + " unit_cost) VALUES (?, 1, 'bulk a', 10, 3.50)",
                    po1Id);
            EngineDb.exec(c,
                    "INSERT INTO purchase_order_lines (purchase_order_id,"
                    + " line_number, description, quantity_ordered,"
                    + " unit_cost) VALUES (?, 2, 'bulk b', 2, 1.25)",
                    po1Id);
            po2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO purchase_orders (shop_id, vendor_id,"
                    + " purchase_order_number, status, ordered_at,"
                    + " expected_at) VALUES (?, ?, ?, 'received', ?, ?)",
                    h.shopId(), vendor2Id, "TPO2-" + suffix,
                    java.sql.Timestamp.valueOf(now.minusDays(40)),
                    java.sql.Timestamp.valueOf(now.minusDays(40)));
            EngineDb.exec(c,
                    "INSERT INTO purchase_order_lines (purchase_order_id,"
                    + " line_number, description, quantity_ordered,"
                    + " unit_cost) VALUES (?, 1, 'line', 1, 10.00)",
                    po2Id);
            po3Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO purchase_orders (shop_id, vendor_id,"
                    + " purchase_order_number, status, expected_at)"
                    + " VALUES (?, ?, ?, 'draft', ?)",
                    h.shopId(), h.vendorId(), "TPO3-" + suffix,
                    java.sql.Timestamp.valueOf(now));

            // Appointments: appt1 today with employee, appt2 30d ago
            // without employee.
            appt1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO appointments (shop_id, customer_id,"
                    + " assigned_employee_id, starts_at, expected_minutes,"
                    + " status) VALUES (?, ?, ?, ?, 60, 'scheduled')",
                    h.shopId(), h.customerId(), employeeId,
                    java.sql.Timestamp.valueOf(now));
            appt2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO appointments (shop_id, customer_id,"
                    + " starts_at, expected_minutes, status)"
                    + " VALUES (?, ?, ?, 30, 'scheduled')",
                    h.shopId(), h.customerId(),
                    java.sql.Timestamp.valueOf(now.minusDays(30)));

            // GL fixtures: posted entry today (Dr CHECKING 50 /
            // Cr LABOR 50), posted entry 40d ago (Dr SHOP EXPENSES 20
            // / Cr CHECKING 20), DRAFT entry today (excluded everywhere).
            acct1000 = accountFor(c, h.shopId(), "1000");
            acct3020 = accountFor(c, h.shopId(), "3020");
            acct5000 = accountFor(c, h.shopId(), "5000");

            je1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO journal_entries (shop_id, entry_number,"
                    + " entry_date, description, status)"
                    + " VALUES (?, ?, ?, 'Test entry one', 'posted')",
                    h.shopId(), "TJE1-" + suffix, today);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit,"
                    + " description) VALUES (?, 1, ?, 50.00, 0.00,"
                    + " 'draw in')", je1Id, acct1000);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit,"
                    + " description) VALUES (?, 2, ?, 0.00, 50.00,"
                    + " 'labor rev')", je1Id, acct3020);

            je2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO journal_entries (shop_id, entry_number,"
                    + " entry_date, description, status)"
                    + " VALUES (?, ?, ?, 'Test entry two', 'posted')",
                    h.shopId(), "TJE2-" + suffix, today.minusDays(40));
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit,"
                    + " description) VALUES (?, 1, ?, 20.00, 0.00,"
                    + " 'expense')", je2Id, acct5000);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit,"
                    + " description) VALUES (?, 2, ?, 0.00, 20.00,"
                    + " 'cash out')", je2Id, acct1000);

            je3Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO journal_entries (shop_id, entry_number,"
                    + " entry_date, description, status)"
                    + " VALUES (?, ?, ?, 'Test draft entry', 'draft')",
                    h.shopId(), "TJE3-" + suffix, today);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 1, ?, 999.00, 0.00)", je3Id, acct1000);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 2, ?, 0.00, 999.00)", je3Id, acct3020);
        }
    }

    private static long accountFor(Connection c, long shopId, String code)
            throws Exception {
        Long id = EngineDb.querySingle(c,
                "SELECT ledger_account_id FROM ledger_accounts"
                + " WHERE shop_id = ? AND account_code = ?",
                rs -> rs.getLong(1), shopId, code);
        if (id == null) throw new IllegalStateException("no account " + code);
        return id;
    }

    private ReportService.ReportResult run(ReportFamily family,
            LocalDate from, LocalDate to, Map<String, Object> filters) {
        return family.execute(new ReportService.ReportParams(
                from, to, filters, 0, 100, "", "asc"));
    }

    private ReportService.ReportResult run(ReportFamily family,
            Map<String, Object> filters) {
        return run(family, null, null, filters);
    }

    private static void num(String expected, Object actual, String what) {
        assertEquals(0, new BigDecimal(expected)
                .compareTo(new BigDecimal(actual.toString())),
                what + ": expected " + expected + " got " + actual);
    }

    private static void scale2(Object actual, String what) {
        assertTrue(actual instanceof BigDecimal
                && ((BigDecimal) actual).scale() == 2,
                what + ": money must be BigDecimal scale 2, got " + actual);
    }

    private static void rows(int expected,
            ReportService.ReportResult result, String what) {
        assertEquals(expected, result.rows().size(), what + " rows");
        assertEquals(expected, result.totalCount(), what + " totalCount");
    }

    private static Map<String, Object> rowBy(
            List<Map<String, Object>> rows, String key, Object value) {
        // Compare as strings: unsigned BIGINT columns come back from
        // getObject as Long/BigInteger/BigDecimal depending on range.
        String vs = String.valueOf(value);
        return rows.stream()
                .filter(r -> vs.equals(String.valueOf(r.get(key))))
                .findFirst().orElseThrow();
    }

    // ---- AP families -------------------------------------------------

    @Test
    void apPaymentsDefaultAndDatedAndVendorFilter() {
        // Default (no dates): the old build NPE'd here — List.of(null).
        var all = run(apPayments, Map.of());
        rows(4, all, "ap-payments all");
        Map<String, Object> vp1 = rowBy(all.rows(), "reference",
                "VPAY1-" + suffix);
        assertEquals(vendorName, vp1.get("vendorName"));
        num("35.00", vp1.get("amount"), "vp1 amount");
        scale2(vp1.get("amount"), "vp1 amount scale");
        assertEquals(TestEnv.dbToday().toString(), vp1.get("paidAt"));
        assertEquals("CHECK", vp1.get("method"));

        // from=today: vp1 + vp3 (vp2 is 10d old, vp4 today too).
        rows(3, run(apPayments, TestEnv.dbToday(), null, Map.of()),
                "ap-payments from today");
        // to=today: whole-day window keeps today's payments AND the
        // 10d-old vp2 (inclusive upper bound).
        rows(4, run(apPayments, null, TestEnv.dbToday(), Map.of()),
                "ap-payments to today");
        // from+to 10-day window excludes today-only vp3/vp4? No:
        // window [today-10, today] keeps vp1, vp2, vp3, vp4 minus
        // nothing -> vp2 exactly 10d ago is inside the inclusive window.
        rows(4, run(apPayments, TestEnv.dbToday().minusDays(10),
                TestEnv.dbToday(), Map.of()), "ap-payments 10d window");

        rows(3, run(apPayments, Map.of("vendor",
                String.valueOf(env.handles().vendorId()))),
                "ap-payments vendor 1");
        rows(1, run(apPayments, Map.of("vendor",
                String.valueOf(vendor2Id))), "ap-payments vendor 2");
        assertThrows(ErrsException.Validation.class,
                () -> run(apPayments, Map.of("vendor", "abc")),
                "malformed vendor filter must 400");
    }

    @Test
    void apPurchaseOrderSchemaFix() {
        var all = run(apPo, Map.of());
        rows(3, all, "ap-po all");

        Map<String, Object> po1 = rowBy(all.rows(), "poNumber",
                "TPO1-" + suffix);
        assertEquals(vendorName, po1.get("vendorName"));
        assertEquals("ordered", po1.get("status"));
        // 10 x 3.50 + 2 x 1.25 = 37.50 (per-line round2 then SUM).
        num("37.50", po1.get("total"), "po1 total");
        scale2(po1.get("total"), "po1 total scale");
        assertEquals(TestEnv.dbToday().toString(), po1.get("expectedAt"));

        Map<String, Object> po2 = rowBy(all.rows(), "poNumber",
                "TPO2-" + suffix);
        assertEquals("received", po2.get("status"));
        num("10.00", po2.get("total"), "po2 total");

        // PO without lines reports 0.00, not null.
        Map<String, Object> po3 = rowBy(all.rows(), "poNumber",
                "TPO3-" + suffix);
        num("0.00", po3.get("total"), "po3 total");

        rows(2, run(apPo, Map.of("vendor",
                String.valueOf(env.handles().vendorId()))),
                "ap-po vendor 1");
        rows(1, run(apPo, Map.of("vendor", String.valueOf(vendor2Id))),
                "ap-po vendor 2");
        assertThrows(ErrsException.Validation.class,
                () -> run(apPo, Map.of("vendor", "abc")),
                "malformed vendor filter must 400");
    }

    @Test
    void apPurchasesDateAndVendor() {
        var all = run(apPurchases, Map.of());
        rows(2, all, "ap-purchases all");
        Map<String, Object> bill1 = rowBy(all.rows(), "billNumber",
                "BILL1-" + suffix);
        assertEquals(vendorName, bill1.get("vendorName"));
        assertEquals(TestEnv.dbToday().toString(), bill1.get("billDate"));
        num("100.00", bill1.get("subtotal"), "bill1 subtotal");
        num("8.25", bill1.get("taxAmount"), "bill1 tax");
        num("108.25", bill1.get("totalAmount"), "bill1 total");
        scale2(bill1.get("totalAmount"), "bill1 total scale");

        // bill_date is a DATE column: inclusive [from, to].
        rows(1, run(apPurchases, TestEnv.dbToday(), null, Map.of()),
                "ap-purchases from today");
        // to=today keeps bill1 (today) AND bill2 (40d ago, inclusive).
        rows(2, run(apPurchases, null, TestEnv.dbToday(), Map.of()),
                "ap-purchases to today");
        rows(1, run(apPurchases, TestEnv.dbToday().minusDays(5),
                TestEnv.dbToday(), Map.of()), "ap-purchases 5d window");

        rows(1, run(apPurchases, Map.of("vendor",
                String.valueOf(env.handles().vendorId()))),
                "ap-purchases vendor 1");
        rows(1, run(apPurchases, Map.of("vendor",
                String.valueOf(vendor2Id))), "ap-purchases vendor 2");
        assertThrows(ErrsException.Validation.class,
                () -> run(apPurchases, Map.of("vendor", "abc")),
                "malformed vendor filter must 400");
    }

    @Test
    void checkPrintAndCheckRegisterAndDeposit() {
        // check-print lists every payment method.
        var print = run(checkPrint, Map.of());
        rows(4, print, "check-print all");
        Map<String, Object> vp1 = rowBy(print.rows(), "reference",
                "VPAY1-" + suffix);
        num("35.00", vp1.get("amount"), "print vp1 amount");
        scale2(vp1.get("amount"), "print vp1 amount scale");
        assertEquals(TestEnv.dbToday().toString(), vp1.get("paidAt"));
        rows(3, run(checkPrint, TestEnv.dbToday(), null, Map.of()),
                "check-print from today");
        rows(1, run(checkPrint, Map.of("vendor",
                String.valueOf(vendor2Id))), "check-print vendor 2");
        assertThrows(ErrsException.Validation.class,
                () -> run(checkPrint, Map.of("vendor", "abc")),
                "malformed vendor filter must 400");

        // check-register: CHECK payments only.
        var register = run(checkRegister, Map.of());
        rows(2, register, "check-register all");
        Map<String, Object> reg1 = rowBy(register.rows(), "checkNumber",
                "VPAY1-" + suffix);
        assertEquals(vendorName, reg1.get("vendorName"));
        num("35.00", reg1.get("amount"), "register vp1 amount");
        scale2(reg1.get("amount"), "register vp1 amount scale");
        rows(2, run(checkRegister, TestEnv.dbToday(), null, Map.of()),
                "check-register from today");
        rows(1, run(checkRegister, Map.of("vendor",
                String.valueOf(env.handles().vendorId()))),
                "check-register vendor 1");
        assertThrows(ErrsException.Validation.class,
                () -> run(checkRegister, Map.of("vendor", "abc")),
                "malformed vendor filter must 400");

        // deposit: CHECK + CASH payments only (vp1, vp2, vp4).
        var dep = run(deposit, Map.of());
        rows(3, dep, "deposit all");
        Map<String, Object> dep1 = rowBy(dep.rows(), "vendorName",
                vendorName);
        // Two vendor-1 rows exist (vp1 CHECK today, vp2 CASH 10d ago):
        // rowBy picks the first; assert via the dated window instead.
        assertTrue(dep1.get("method").toString().equals("CHECK")
                || dep1.get("method").toString().equals("CASH"),
                "deposit methods must be CHECK/CASH");
        var depToday = run(deposit, TestEnv.dbToday(), null, Map.of());
        rows(2, depToday, "deposit from today");
        for (Map<String, Object> r : depToday.rows()) {
            assertTrue(List.of("CHECK", "CASH").contains(
                    r.get("method").toString()),
                    "deposit row method " + r.get("method"));
        }
        assertThrows(ErrsException.Validation.class,
                () -> run(deposit, Map.of("vendor", "abc")),
                "malformed vendor filter must 400");
    }

    // ---- System families ---------------------------------------------

    @Test
    void cashDrawCheckingActivity() {
        // Posted CHECKING (1000) lines only: je1 Dr 50 today, je2
        // Cr 20 40d ago. The draft entry (999) never appears.
        var all = run(cashDraw, Map.of());
        rows(2, all, "cash-draw all");
        Map<String, Object> drawIn = rowBy(all.rows(), "description",
                "draw in");
        assertEquals(TestEnv.dbToday().toString(), drawIn.get("entryDate"));
        num("50.00", drawIn.get("debit"), "draw-in debit");
        num("0.00", drawIn.get("credit"), "draw-in credit");
        scale2(drawIn.get("debit"), "draw-in debit scale");
        Map<String, Object> cashOut = rowBy(all.rows(), "description",
                "cash out");
        num("0.00", cashOut.get("debit"), "cash-out debit");
        num("20.00", cashOut.get("credit"), "cash-out credit");

        rows(1, run(cashDraw, TestEnv.dbToday(), null, Map.of()),
                "cash-draw from today");
        // 5-day window: only je1 (today) is inside; je2 is 40d old.
        rows(1, run(cashDraw, TestEnv.dbToday().minusDays(5),
                TestEnv.dbToday(), Map.of()), "cash-draw 5d window");
        rows(2, run(cashDraw, Map.of("account",
                String.valueOf(acct1000))), "cash-draw account 1000");
        rows(0, run(cashDraw, Map.of("account",
                String.valueOf(acct3020))), "cash-draw account 3020");
        assertThrows(ErrsException.Validation.class,
                () -> run(cashDraw, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    /**
     * QA item 3: gl-sources-of-funds / gl-chart-of-accounts /
     * bank-accounts previously kept DRAFT entry lines in their
     * balances (LEFT JOIN chain filtered j.status on the entries
     * join instead of excluding drafts), and sources-of-funds'
     * count query ignored its balance != 0 row filter, so exports
     * were rejected with "(2 of 5 records)".
     */
    @Test
    void glListingsUsePostedBalancesAndMatchCounts() {
        // TestEnv's seeded chart has no equity account: add one with
        // a posted capital contribution (Dr CHECKING 500 / Cr EQUITY
        // 500) plus a draft line on EQUITY that must not count.
        long acctEquity;
        try (Connection c = ds.getConnection()) {
            acctEquity = TestEnv.insertReturnKey(c,
                    "INSERT INTO ledger_accounts (shop_id, account_code,"
                    + " name, account_type) VALUES (?, '3000',"
                    + " 'OWNERS EQUITY', 'equity')", env.handles().shopId());
            long jeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO journal_entries (shop_id, entry_number,"
                    + " entry_date, description, status)"
                    + " VALUES (?, ?, ?, 'Capital in', 'posted')",
                    env.handles().shopId(), "TJE4-" + suffix,
                    TestEnv.dbToday());
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 1, ?, 500.00, 0.00)", jeId, acct1000);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 2, ?, 0.00, 500.00)", jeId, acctEquity);
            long draftId = TestEnv.insertReturnKey(c,
                    "INSERT INTO journal_entries (shop_id, entry_number,"
                    + " entry_date, description, status)"
                    + " VALUES (?, ?, ?, 'Draft capital', 'draft')",
                    env.handles().shopId(), "TJE5-" + suffix,
                    TestEnv.dbToday());
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 1, ?, 777.00, 0.00)", draftId,
                    acctEquity);
        } catch (Exception e) {
            throw new IllegalStateException("equity fixture", e);
        }

        // sources-of-funds: only the nonzero-balance equity account;
        // the draft line never moves it; count == row set. Equity
        // credit balances are negative under the report's
        // debit-minus-credit convention (same as gl-balance-sheet).
        var funds = run(glSources, Map.of());
        rows(1, funds, "sources-of-funds");
        assertEquals(1, funds.totalCount(),
                "count matches the row set (no export rejection)");
        num("-500.00", funds.rows().get(0).get("balance"),
                "posted capital balance");

        // chart-of-accounts: CHECKING = 50 - 20 + 500 = 530.00
        // (draft 999 excluded); EQUITY = -500.00 (draft 777 excluded).
        var chart = run(glChart, Map.of());
        num("530.00", rowBy(chart.rows(), "accountCode", "1000")
                .get("balance"), "checking posted balance");
        num("-500.00", rowBy(chart.rows(), "accountCode", "3000")
                .get("balance"), "equity posted balance");

        // bank-accounts (asset accounts, code 10x): CHECKING = 530.00.
        var banks = run(bankAccounts, Map.of());
        rows(2, banks, "bank-accounts");
        num("530.00", rowBy(banks.rows(), "accountCode", "1000")
                .get("balance"), "bank posted balance");
    }

    @Test
    void appointmentsListAndFilters() {
        var all = run(appointments, Map.of());
        rows(2, all, "appointments all");
        Map<String, Object> appt1 = rowBy(all.rows(), "minutes", 60);
        assertEquals(TestEnv.dbToday().toString(), appt1.get("startsAt"));
        assertEquals(customerName, appt1.get("customer"));
        assertEquals("Test Employee", appt1.get("employee"));
        assertEquals("scheduled", appt1.get("status"));
        Map<String, Object> appt2 = rowBy(all.rows(), "minutes", 30);
        assertTrue(appt2.get("employee").toString().trim().isEmpty(),
                "unassigned appointment employee must be blank");

        // starts_at is DATETIME: whole-day inclusive window.
        rows(1, run(appointments, TestEnv.dbToday(), null, Map.of()),
                "appointments from today");
        // to=today keeps appt1 (today) AND appt2 (30d ago, inclusive).
        rows(2, run(appointments, null, TestEnv.dbToday(), Map.of()),
                "appointments to today");
        // to=yesterday drops appt1 (today), keeps appt2 (30d ago).
        rows(1, run(appointments, null, TestEnv.dbToday().minusDays(1),
                Map.of()), "appointments to yesterday");

        rows(1, run(appointments, Map.of("employee",
                String.valueOf(employeeId))), "appointments employee");
        assertThrows(ErrsException.Validation.class,
                () -> run(appointments, Map.of("employee", "abc")),
                "malformed employee filter must 400");
    }

    // ---- GL families --------------------------------------------------

    @Test
    void glBalanceSheetAsOf() {
        // As of today: CHECKING = Dr 50 (je1) - Cr 20 (je2) = 30.00.
        // Only nonzero asset/liability/equity accounts appear; the
        // draft entry never counts.
        var asOf = run(glBalanceSheet, null, TestEnv.dbToday(), Map.of());
        rows(1, asOf, "balance-sheet as of today");
        Map<String, Object> checking = rowBy(asOf.rows(), "accountCode",
                "1000");
        assertEquals("asset", checking.get("accountType"));
        num("30.00", checking.get("balance"), "checking balance");
        scale2(checking.get("balance"), "checking balance scale");

        // As of yesterday: je2 (40d ago, Cr CHECKING 20) is inside,
        // je1 (today) is not -> balance = 0 debit - 20 credit = -20.00.
        var yesterday = run(glBalanceSheet, null,
                TestEnv.dbToday().minusDays(1), Map.of());
        rows(1, yesterday, "balance-sheet as of yesterday");
        num("-20.00", rowBy(yesterday.rows(), "accountCode", "1000")
                .get("balance"), "checking balance yesterday");

        // No date bound: everything posted counts.
        var all = run(glBalanceSheet, Map.of());
        rows(1, all, "balance-sheet unbounded");
        num("30.00", rowBy(all.rows(), "accountCode", "1000")
                .get("balance"), "checking balance unbounded");

        rows(1, run(glBalanceSheet, Map.of("account",
                String.valueOf(acct1000))), "balance-sheet account 1000");
        rows(0, run(glBalanceSheet, Map.of("account",
                String.valueOf(acct3020))),
                "balance-sheet revenue account excluded");
        assertThrows(ErrsException.Validation.class,
                () -> run(glBalanceSheet, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    @Test
    void glIncomeStatementPeriod() {
        // Period [today-45, today]: LABOR (revenue) Cr 50 -> -50.00;
        // SHOP EXPENSES Dr 20 -> 20.00. Draft entry excluded.
        var period = run(glIncomeStatement,
                TestEnv.dbToday().minusDays(45), TestEnv.dbToday(),
                Map.of());
        rows(2, period, "income-statement period");
        Map<String, Object> labor = rowBy(period.rows(), "accountCode",
                "3020");
        assertEquals("revenue", labor.get("accountType"));
        num("-50.00", labor.get("balance"), "labor balance");
        scale2(labor.get("balance"), "labor balance scale");
        Map<String, Object> expense = rowBy(period.rows(), "accountCode",
                "5000");
        assertEquals("expense", expense.get("accountType"));
        num("20.00", expense.get("balance"), "expense balance");

        // Today only: je2 (40d ago) falls out of the window.
        var todayOnly = run(glIncomeStatement, TestEnv.dbToday(),
                TestEnv.dbToday(), Map.of());
        rows(1, todayOnly, "income-statement today only");
        num("-50.00", rowBy(todayOnly.rows(), "accountCode", "3020")
                .get("balance"), "labor today");

        // Default (no dates): unbounded period, same two accounts.
        rows(2, run(glIncomeStatement, Map.of()),
                "income-statement unbounded");

        rows(1, run(glIncomeStatement, TestEnv.dbToday().minusDays(45),
                TestEnv.dbToday(), Map.of("account",
                        String.valueOf(acct5000))),
                "income-statement account filter");
        assertThrows(ErrsException.Validation.class,
                () -> run(glIncomeStatement, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    @Test
    void glGeneralJournalEntries() {
        // Posted entries only: je1 + je2 (je3 draft excluded).
        // Debit/credit are the entry's line sums.
        var all = run(glGeneralJournal, Map.of());
        rows(2, all, "general-journal all");
        Map<String, Object> je1 = rowBy(all.rows(), "entryNumber",
                "TJE1-" + suffix);
        assertEquals(TestEnv.dbToday().toString(), je1.get("entryDate"));
        assertEquals("Test entry one", je1.get("description"));
        assertEquals("", je1.get("sourceKind"));
        num("50.00", je1.get("debit"), "je1 debit");
        num("50.00", je1.get("credit"), "je1 credit");
        scale2(je1.get("debit"), "je1 debit scale");

        rows(1, run(glGeneralJournal, TestEnv.dbToday(), null, Map.of()),
                "general-journal from today");
        // to=today keeps everything through today: je1 AND je2.
        rows(2, run(glGeneralJournal, null, TestEnv.dbToday(), Map.of()),
                "general-journal to today");
        // to=yesterday drops je1 (today), keeps je2 (40d ago).
        var toYesterday = run(glGeneralJournal, null,
                TestEnv.dbToday().minusDays(1), Map.of());
        rows(1, toYesterday, "general-journal to yesterday");
        assertEquals("TJE2-" + suffix,
                toYesterday.rows().get(0).get("entryNumber"));
        // Both entries touch CHECKING; only je2 touches SHOP EXPENSES.
        rows(2, run(glGeneralJournal, Map.of("account",
                String.valueOf(acct1000))), "general-journal account 1000");
        rows(1, run(glGeneralJournal, Map.of("account",
                String.valueOf(acct5000))), "general-journal account 5000");
        assertThrows(ErrsException.Validation.class,
                () -> run(glGeneralJournal, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    @Test
    void glGeneralLedgerLines() {
        // 4 posted lines (je1: 2, je2: 2); draft entry's lines excluded.
        var all = run(glGeneralLedger, Map.of());
        rows(4, all, "general-ledger all");
        Map<String, Object> drawIn = rowBy(all.rows(), "description",
                "draw in");
        assertEquals("1000", drawIn.get("accountCode"));
        assertEquals("CHECKING", drawIn.get("accountName"));
        assertEquals(TestEnv.dbToday().toString(), drawIn.get("entryDate"));
        num("50.00", drawIn.get("debit"), "draw-in debit");
        scale2(drawIn.get("debit"), "draw-in debit scale");

        rows(2, run(glGeneralLedger, TestEnv.dbToday(), null, Map.of()),
                "general-ledger from today");
        rows(2, run(glGeneralLedger, Map.of("account",
                String.valueOf(acct1000))), "general-ledger account 1000");
        rows(1, run(glGeneralLedger, Map.of("account",
                String.valueOf(acct3020))), "general-ledger account 3020");
        assertThrows(ErrsException.Validation.class,
                () -> run(glGeneralLedger, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    @Test
    void glTransactionDetailsLines() {
        var all = run(glTxnDetails, Map.of());
        rows(4, all, "txn-details all");
        Map<String, Object> drawIn = rowBy(all.rows(), "description",
                "draw in");
        assertEquals("TJE1-" + suffix, drawIn.get("entryNumber"));
        assertEquals(TestEnv.dbToday().toString(), drawIn.get("entryDate"));
        assertEquals("1000", drawIn.get("accountCode"));
        num("50.00", drawIn.get("debit"), "draw-in debit");
        scale2(drawIn.get("debit"), "draw-in debit scale");

        rows(2, run(glTxnDetails, TestEnv.dbToday(), null, Map.of()),
                "txn-details from today");
        // [today-45, today-30] contains only je2 (40d old): its 2 lines.
        rows(2, run(glTxnDetails, TestEnv.dbToday().minusDays(45),
                TestEnv.dbToday().minusDays(30), Map.of()),
                "txn-details 45..30d window");
        rows(2, run(glTxnDetails, Map.of("account",
                String.valueOf(acct1000))), "txn-details account 1000");
        assertThrows(ErrsException.Validation.class,
                () -> run(glTxnDetails, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    @Test
    void glTransactionSummaryByAccount() {
        // Unbounded: CHECKING (Dr 50 / Cr 20 / net 30), LABOR (Cr 50 /
        // net -50), SHOP EXPENSES (Dr 20 / net 20). Draft excluded.
        var all = run(glTxnSummary, Map.of());
        rows(3, all, "txn-summary all");
        Map<String, Object> checking = rowBy(all.rows(), "accountCode",
                "1000");
        num("50.00", checking.get("totalDebit"), "checking debit");
        num("20.00", checking.get("totalCredit"), "checking credit");
        num("30.00", checking.get("netBalance"), "checking net");
        scale2(checking.get("netBalance"), "checking net scale");
        Map<String, Object> labor = rowBy(all.rows(), "accountCode",
                "3020");
        num("-50.00", labor.get("netBalance"), "labor net");

        // Today only: je2 (40d ago) falls out -> CHECKING net 50,
        // LABOR net -50; SHOP EXPENSES has no activity in the window.
        var todayOnly = run(glTxnSummary, TestEnv.dbToday(),
                TestEnv.dbToday(), Map.of());
        rows(2, todayOnly, "txn-summary today only");
        num("50.00", rowBy(todayOnly.rows(), "accountCode", "1000")
                .get("netBalance"), "checking net today");

        rows(1, run(glTxnSummary, Map.of("account",
                String.valueOf(acct1000))), "txn-summary account 1000");
        assertThrows(ErrsException.Validation.class,
                () -> run(glTxnSummary, Map.of("account", "abc")),
                "malformed account filter must 400");
    }

    @Test
    void legacyNameCoverageRegister() {
        List<ReportFamily> families = List.of(
                apPayments, apPo, apPurchases, deposit,
                checkPrint, checkRegister, cashDraw, appointments,
                glBalanceSheet, glGeneralJournal, glGeneralLedger,
                glIncomeStatement, glTxnDetails, glTxnSummary);

        Map<String, Set<String>> expectedLegacy = Map.ofEntries(
                Map.entry("ap-payments", Set.of("rptAPPaymentSub")),
                Map.entry("ap-po", Set.of("rptAPPurchaseOrder")),
                Map.entry("ap-purchases", Set.of("rptAPPurchasesDR")),
                Map.entry("deposit", Set.of("rptDeposit", "rptDepositPaySub")),
                Map.entry("check-print", Set.of("rptCheckPrintBottom",
                        "rptCheckPrintContinuous", "rptCheckPrintTop",
                        "rptCheckStub")),
                Map.entry("check-register", Set.of("rptCheckRegister")),
                Map.entry("cash-draw", Set.of("rptCashDraw")),
                Map.entry("appointments", Set.of("rptAppointmentAll",
                        "rptAppointmentDates")),
                Map.entry("gl-balance-sheet", Set.of("rptGLBalanceSheet")),
                Map.entry("gl-general-journal", Set.of("rptGLGeneralJournal",
                        "rptGLGeneralJournalAllEntries",
                        "rptGLGeneralJournalReport")),
                Map.entry("gl-general-ledger", Set.of("rptGLGeneralLedger",
                        "rptGLGeneralLedgerSetup")),
                Map.entry("gl-income-statement",
                        Set.of("rptGLIncomeStatement")),
                Map.entry("gl-txn-details", Set.of(
                        "rptGLTransactionDetailsByAccount/Subaccount",
                        "rptGLTransactionDetailsbyDate/Account",
                        "rptGLTransactionDetailsbyDate/GL ID")),
                Map.entry("gl-txn-summary", Set.of(
                        "rptGLTransactionSummarybyAccount",
                        "rptGLTransactionSummarybyAccount/SubAccount",
                        "rptGLTransactionSummarybyDate")));

        Map<String, String> expectedCategory = Map.ofEntries(
                Map.entry("ap-payments", "AP"), Map.entry("ap-po", "AP"),
                Map.entry("ap-purchases", "AP"),
                Map.entry("deposit", "AP"), Map.entry("check-print", "AP"),
                Map.entry("check-register", "AP"),
                Map.entry("cash-draw", "System"),
                Map.entry("appointments", "System"),
                Map.entry("gl-balance-sheet", "GL"),
                Map.entry("gl-general-journal", "GL"),
                Map.entry("gl-general-ledger", "GL"),
                Map.entry("gl-income-statement", "GL"),
                Map.entry("gl-txn-details", "GL"),
                Map.entry("gl-txn-summary", "GL"));

        Set<String> actualNames = new HashSet<>();
        for (ReportFamily f : families) {
            String id = f.reportId();
            assertEquals(expectedLegacy.get(id),
                    new HashSet<>(f.legacyReportNames()),
                    id + " legacy names");
            assertEquals(expectedCategory.get(id), f.category(),
                    id + " category");
            actualNames.addAll(f.legacyReportNames());
        }
        assertEquals(26, actualNames.size(),
                "14 families consolidate 26 legacy names");
        assertEquals(14, new HashSet<>(families.stream()
                .map(ReportFamily::reportId).toList()).size(),
                "distinct report ids");
    }

    @AfterEach
    void closeFixtures() throws Exception {
        // fx-fix-fixture-hygiene: env closure removes the AP fixtures
        // (bills, payments, POs, journal entries — all shop-scoped);
        // the second vendor and the employee are global planters.
        TestEnv.closeAll(env);
        TestEnv.deleteVendorFixtures(ds, vendor2Id);
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM employees WHERE employee_id = ?",
                    employeeId);
        }
    }
}
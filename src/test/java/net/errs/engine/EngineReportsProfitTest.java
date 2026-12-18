package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.ap.OrderFormReport;
import net.errs.internal.reports.ar.ArDetailAgingReport;
import net.errs.internal.reports.gl.GlTrialBalanceReport;
import net.errs.internal.reports.marketing.ProfitCustListReport;
import net.errs.internal.reports.marketing.ProfitDetailReport;
import net.errs.internal.reports.marketing.ProfitLabelsPostcardsReport;
import net.errs.internal.reports.system.InterfaceExportsReport;
import net.errs.internal.reports.system.PaymentMethodsSubReport;
import net.errs.internal.reports.system.PreferencesReport;
import net.errs.internal.reports.system.SalesTotalsReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * Profitability/Marketing/System report families: every family
 * executes against a fresh disposable shop seeded with a known
 * fixture (three completed work orders with parts/labor lines, an
 * issued invoice with an allocated payment, a vendor payment, an
 * open purchase order, export links to fixture external systems, and
 * a posted journal entry over parent/child GL accounts). Row counts
 * are exact, which also proves shop isolation: historical rows of
 * other shops cannot leak into shop-scoped families, and the global
 * interface-export family is narrowed by its fixture system codes.
 */
class EngineReportsProfitTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final ReportService reports = new ReportService(new EngineHolder(
            ds, shop, new StandardEnvironment(), "ALLOW", "ON_GROSS"));

    private final String suffix =
            UUID.randomUUID().toString().substring(0, 8);

    private final ProfitDetailReport profitDetail =
            new ProfitDetailReport(reports);
    private final ProfitCustListReport profitCustList =
            new ProfitCustListReport(reports);
    private final ProfitLabelsPostcardsReport labelsPostcards =
            new ProfitLabelsPostcardsReport(reports);
    private final SalesTotalsReport salesTotals =
            new SalesTotalsReport(reports);
    private final InterfaceExportsReport interfaceExports =
            new InterfaceExportsReport(reports);
    private final OrderFormReport orderForm = new OrderFormReport(reports);
    private final PaymentMethodsSubReport paymentMethods =
            new PaymentMethodsSubReport(reports);
    private final PreferencesReport preferences =
            new PreferencesReport(reports);
    private final GlTrialBalanceReport glTrialBalance =
            new GlTrialBalanceReport(reports);
    private final ArDetailAgingReport arAging =
            new ArDetailAgingReport(reports);

    private long business2Id;
    private long personId;
    private long assetId;
    private long laborCodeId;
    private long wo1Id;
    private long wo2Id;
    private long poId;
    private long inv1Id;
    private long inv2Id;
    private long cp1Id;
    private long vp1Id;
    private long peachSysId;
    private long qbSysId;
    private long glParentId;
    private long glChild1Id;
    private long glChild2Id;
    private long jeId;
    private String shopName;
    private String vendorName;

    @BeforeEach
    void seed() throws Exception {
        TestEnv.Handles h = env.handles();
        // Fixture dates derive from the JVM clock, not DB NOW()/
        // CURDATE(): the DB server runs UTC while the JVM runs local
        // time, and around the date boundary the two disagree by a
        // day. Reports window on LocalDate.now(), so fixtures must
        // land in the same window.
        java.sql.Timestamp nowTs = java.sql.Timestamp.valueOf(
                java.time.LocalDateTime.now());
        java.sql.Timestamp oldTs = java.sql.Timestamp.valueOf(
                java.time.LocalDateTime.now().minusDays(40));
        java.sql.Date today = java.sql.Date.valueOf(LocalDate.now());
        java.sql.Date oldDate = java.sql.Date.valueOf(
                LocalDate.now().minusDays(40));
        try (Connection c = ds.getConnection()) {
            shopName = EngineDb.querySingle(c,
                    "SELECT name FROM shops WHERE shop_id = ?",
                    rs -> rs.getString(1), h.shopId());
            vendorName = EngineDb.querySingle(c,
                    "SELECT name FROM vendors WHERE vendor_id = ?",
                    rs -> rs.getString(1), h.vendorId());
            business2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", "TEST PROFIT B " + suffix);
            personId = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, first_name,"
                    + " last_name) VALUES ('person', 'Profit', 'Person')");
            for (long cid : new long[]{h.customerId(), business2Id,
                    personId}) {
                EngineDb.exec(c,
                        "INSERT INTO customer_addresses (customer_id,"
                        + " address_kind, recipient, address_line1, city,"
                        + " region, postal_code, country_code)"
                        + " VALUES (?, 'billing', 'Mail', '1 Test Way',"
                        + " 'Test City', 'TS', '10001', 'US')", cid);
            }
            assetId = TestEnv.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, manufacturer, model,"
                    + " model_year) VALUES ('vehicle', 'Test Make',"
                    + " 'Test Model', 2020)");
            laborCodeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO labor_codes (code, title) VALUES (?, ?)",
                    "TLABP-" + suffix, "Test Profit Labor");

            wo1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at, completed_at,"
                    + " asset_id) VALUES (?, ?, ?, 'completed', ?, ?,"
                    + " ?)", "TWP1-" + suffix, h.shopId(),
                    h.customerId(), nowTs, nowTs, assetId);
            wo2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at, completed_at)"
                    + " VALUES (?, ?, ?, 'completed', ?, ?)",
                    "TWP2-" + suffix, h.shopId(), business2Id,
                    oldTs, oldTs);
            long wo3Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at, completed_at)"
                    + " VALUES (?, ?, ?, 'completed', ?, ?)",
                    "TWP3-" + suffix, h.shopId(), personId,
                    oldTs, oldTs);

            EngineDb.exec(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " unit_cost, taxable) VALUES (?, ?, 1,"
                    + " 'Oil filter', 2, 10.00, 4.00, 1)",
                    wo1Id, h.partStockId());
            EngineDb.exec(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " unit_cost, taxable) VALUES (?, ?, 1,"
                    + " 'Brake pads', 1, 25.00, 10.00, 1)",
                    wo2Id, h.partStockId());
            EngineDb.exec(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " unit_cost, taxable) VALUES (?, ?, 1,"
                    + " 'Air filter', 1, 5.00, 2.00, 1)",
                    wo3Id, h.partStockId());
            EngineDb.exec(c,
                    "INSERT INTO work_order_labor (work_order_id,"
                    + " labor_code_id, line_number, description,"
                    + " actual_hours, hourly_rate, taxable) VALUES (?, ?,"
                    + " 1, 'diagnosis', 1.5, 90.00, 0)",
                    wo1Id, laborCodeId);

            // Invoices: inv1 issued today (wo1, allocated payment),
            // inv2 issued 40 days ago (wo2, unpaid).
            inv1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO invoices (shop_id, customer_id,"
                    + " work_order_id, invoice_number, status, issued_on,"
                    + " subtotal, tax_amount, total_amount) VALUES (?, ?,"
                    + " ?, ?, 'issued', ?, 155.00, 0.00, 155.00)",
                    h.shopId(), h.customerId(), wo1Id, "INVP1-" + suffix,
                    today);
            inv2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO invoices (shop_id, customer_id,"
                    + " work_order_id, invoice_number, status, issued_on,"
                    + " subtotal, tax_amount, total_amount) VALUES (?, ?,"
                    + " ?, ?, 'issued', ?, 25.00, 0.00, 25.00)",
                    h.shopId(), business2Id, wo2Id, "INVP2-" + suffix,
                    oldDate);
            cp1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at)"
                    + " VALUES (?, ?, 'receipt', 'CASH', 40.00, ?)",
                    h.shopId(), h.customerId(), nowTs);
            EngineDb.exec(c,
                    "INSERT INTO customer_payment_allocations"
                    + " (customer_payment_id, invoice_id, customer_id,"
                    + " amount) VALUES (?, ?, ?, 40.00)",
                    cp1Id, inv1Id, h.customerId());
            vp1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendor_payments (shop_id, vendor_id,"
                    + " amount, paid_at, payment_method) VALUES (?, ?,"
                    + " 35.00, ?, 'CHECK')", h.shopId(), h.vendorId(),
                    nowTs);

            poId = TestEnv.insertReturnKey(c,
                    "INSERT INTO purchase_orders (shop_id, vendor_id,"
                    + " purchase_order_number, status, ordered_at)"
                    + " VALUES (?, ?, ?, 'ordered', ?)",
                    h.shopId(), h.vendorId(), "TPOF-" + suffix, nowTs);
            EngineDb.exec(c,
                    "INSERT INTO purchase_order_lines (purchase_order_id,"
                    + " line_number, part_id, description,"
                    + " quantity_ordered, unit_cost) VALUES (?, 1, ?,"
                    + " 'profit bulk', 10, 3.50)", poId, h.partStockId());

            peachSysId = TestEnv.insertReturnKey(c,
                    "INSERT INTO external_systems (system_code,"
                    + " display_name, system_kind) VALUES (?, ?,"
                    + " 'accounting')", "PEACH-TEST-" + suffix,
                    "Test Peachtree Export");
            qbSysId = TestEnv.insertReturnKey(c,
                    "INSERT INTO external_systems (system_code,"
                    + " display_name, system_kind) VALUES (?, ?,"
                    + " 'accounting')", "QB-TEST-" + suffix,
                    "Test QuickBooks Export");
            EngineDb.exec(c,
                    "INSERT INTO external_record_links (external_system_id,"
                    + " entity_type, local_id, external_table,"
                    + " external_id) VALUES (?, 'customer_payment', ?,"
                    + " 'tblPayments', 'TP-1')", peachSysId, cp1Id);
            EngineDb.exec(c,
                    "INSERT INTO external_record_links (external_system_id,"
                    + " entity_type, local_id, external_table,"
                    + " external_id) VALUES (?, 'work_order', ?,"
                    + " 'tblWorkorders', 'TW-1')", qbSysId, wo1Id);

            glParentId = TestEnv.insertReturnKey(c,
                    "INSERT INTO ledger_accounts (shop_id, account_code,"
                    + " name, account_type) VALUES (?, ?, 'Test GL Parent',"
                    + " 'asset')", h.shopId(), "GLP-" + suffix);
            glChild1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO ledger_accounts (shop_id, account_code,"
                    + " name, account_type, parent_account_id) VALUES (?, ?,"
                    + " 'Test GL Child 1', 'asset', ?)", h.shopId(),
                    "GLC1-" + suffix, glParentId);
            glChild2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO ledger_accounts (shop_id, account_code,"
                    + " name, account_type, parent_account_id) VALUES (?, ?,"
                    + " 'Test GL Child 2', 'asset', ?)", h.shopId(),
                    "GLC2-" + suffix, glParentId);
            long revenueAccountId = EngineDb.querySingle(c,
                    "SELECT ledger_account_id FROM ledger_accounts"
                    + " WHERE shop_id = ? AND account_code = '3020'",
                    rs -> rs.getLong(1), h.shopId());
            jeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO journal_entries (shop_id, entry_number,"
                    + " entry_date, status) VALUES (?, ?, ?, 'posted')",
                    h.shopId(), "TJEP-" + suffix, today);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 1, ?, 30.00, 0.00)",
                    jeId, glChild1Id);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 2, ?, 20.00, 0.00)",
                    jeId, glChild2Id);
            EngineDb.exec(c,
                    "INSERT INTO journal_lines (journal_entry_id,"
                    + " line_number, ledger_account_id, debit, credit)"
                    + " VALUES (?, 3, ?, 0.00, 50.00)",
                    jeId, revenueAccountId);
        }
    }

    private ReportService.ReportResult run(ReportFamily family,
            Map<String, Object> filters) {
        return family.execute(new ReportService.ReportParams(
                null, null, filters, 0, 100, "", "asc"));
    }

    private static void num(String expected, Object actual, String what) {
        assertEquals(0, new BigDecimal(expected)
                .compareTo(new BigDecimal(actual.toString())),
                what + ": expected " + expected + " got " + actual);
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

    /** Fixture customer's company name. Report rows carry the business
     *  name, not the raw customer id (ID-leak fix), so row lookups key
     *  on the name resolved from the fixture. */
    private String fixtureCustomerName() throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT company_name FROM customers"
                    + " WHERE customer_id = ?",
                    rs -> rs.getString(1), env.handles().customerId());
        }
    }

    @Test
    void profitDetailAndScope() {
        var r = run(profitDetail, Map.of());
        rows(3, r, "profit-detail");

        Map<String, Object> wo1 = rowBy(r.rows(), "woNumber",
                "TWP1-" + suffix);
        num("20.00", wo1.get("partsRevenue"), "wo1 parts revenue");
        num("8.00", wo1.get("partsCost"), "wo1 parts cost");
        num("135.00", wo1.get("laborRevenue"), "wo1 labor revenue");
        num("155.00", wo1.get("totalRevenue"), "wo1 total revenue");
        num("8.00", wo1.get("totalCost"), "wo1 total cost");
        num("147.00", wo1.get("margin"), "wo1 margin");

        Map<String, Object> wo2 = rowBy(r.rows(), "woNumber",
                "TWP2-" + suffix);
        num("25.00", wo2.get("totalRevenue"), "wo2 total revenue");
        num("15.00", wo2.get("margin"), "wo2 margin");

        // parts-only scope reproduces the alt variant's table set:
        // no labor revenue.
        var partsOnly = run(profitDetail, Map.of("scope", "parts"));
        rows(3, partsOnly, "profit-detail parts scope");
        Map<String, Object> po1 = rowBy(partsOnly.rows(), "woNumber",
                "TWP1-" + suffix);
        num("0", po1.get("laborRevenue"), "parts-scope labor revenue");
        num("20.00", po1.get("totalRevenue"), "parts-scope total revenue");
        num("12.00", po1.get("margin"), "parts-scope margin");

        // date filter keeps only today's completed WO.
        var dated = profitDetail.execute(new ReportService.ReportParams(
                LocalDate.now(), null, Map.of(), 0, 100, "", "asc"));
        rows(1, dated, "profit-detail dated");

        // customer filters: id and name search.
        rows(1, run(profitDetail, Map.of("customer",
                String.valueOf(env.handles().customerId()))),
                "profit-detail customer id");
        rows(1, run(profitDetail, Map.of("customer", "TEST PROFIT B")),
                "profit-detail customer name");

        assertThrows(ErrsException.Validation.class,
                () -> run(profitDetail, Map.of("scope", "bogus")));
    }

    @Test
    void profitCustomerListSegments() throws Exception {
        var all = run(profitCustList, Map.of());
        rows(3, all, "profit-cust-list all");
        Map<String, Object> cust = rowBy(all.rows(), "customerName",
                fixtureCustomerName());
        num("1", cust.get("woCount"), "wo count");
        num("155.00", cust.get("revenue"), "revenue");
        num("8.00", cust.get("cost"), "cost");
        num("147.00", cust.get("margin"), "margin");

        // com = commercial (business) customers only.
        rows(2, run(profitCustList, Map.of("segment", "com")),
                "profit-cust-list com");
        // labor = customers with completed-WO labor revenue.
        rows(1, run(profitCustList, Map.of("segment", "labor")),
                "profit-cust-list labor");

        assertThrows(ErrsException.Validation.class,
                () -> run(profitCustList, Map.of("segment", "bogus")));
    }

    @Test
    void labelsPostcardsFormatsAndSegments() throws Exception {
        var r = run(labelsPostcards, Map.of());
        rows(3, r, "labels-postcards");
        assertEquals("4145", r.metadata().get("format"));
        assertEquals("label", r.metadata().get("layout"));

        // the WO-linked vehicle shows on the owning customer's row.
        Map<String, Object> cust = rowBy(r.rows(), "customerName",
                fixtureCustomerName());
        assertEquals("Test Make", cust.get("vehicleMake"));
        assertEquals(2020, ((Number) cust.get("vehicleYear")).intValue());
        assertEquals("1 Test Way", cust.get("addressLine1"));

        // postcard variant: same data, layout metadata flips.
        var pc = run(labelsPostcards, Map.of("format", "5389"));
        rows(3, pc, "postcards 5389");
        assertEquals("postcard", pc.metadata().get("layout"));

        rows(1, run(labelsPostcards, Map.of("q", "TEST PROFIT B")),
                "labels search");
        rows(2, run(labelsPostcards, Map.of("segment", "com")),
                "labels com segment");

        assertThrows(ErrsException.Validation.class,
                () -> run(labelsPostcards, Map.of("format", "9999")));
    }

    @Test
    void salesTotalsPeriods() throws Exception {
        var mtd = run(salesTotals, Map.of());
        rows(1, mtd, "sales mtd");
        Map<String, Object> row = mtd.rows().get(0);
        assertEquals(LocalDate.now().toString(), row.get("salesDate"));
        num("1", row.get("invoiceCount"), "mtd invoices");
        num("1", row.get("woCount"), "mtd work orders");
        num("155.00", row.get("totalAmount"), "mtd total");
        num("1", row.get("paymentCount"), "mtd payments");
        num("40.00", row.get("paymentsTotal"), "mtd payments total");

        // YTD window computed independently from the fixture shop.
        var ytd = run(salesTotals, Map.of("period", "ytd"));
        long expectedYtd;
        try (Connection c = ds.getConnection()) {
            expectedYtd = EngineDb.querySingle(c,
                    "SELECT COUNT(DISTINCT DATE(issued_on)) FROM invoices"
                    + " WHERE shop_id = ? AND status <> 'void'"
                    + " AND issued_on IS NOT NULL AND issued_on >= ?"
                    + " AND issued_on <= ?",
                    rs -> rs.getLong(1), env.handles().shopId(),
                    LocalDate.of(LocalDate.now().getYear(), 1, 1),
                    LocalDate.now());
        }
        assertEquals(expectedYtd, ytd.totalCount(), "sales ytd count");
        assertTrue(ytd.totalCount() >= mtd.totalCount(), "ytd >= mtd");

        var qtd = run(salesTotals, Map.of("period", "qtd"));
        assertTrue(qtd.totalCount() >= 1 && qtd.totalCount() <= 2,
                "sales qtd count");

        // explicit from/to override the period window.
        var dated = salesTotals.execute(new ReportService.ReportParams(
                LocalDate.now().minusDays(50), LocalDate.now(),
                Map.of(), 0, 100, "", "asc"));
        rows(2, dated, "sales dated");

        assertThrows(ErrsException.Validation.class,
                () -> run(salesTotals, Map.of("period", "weekly")));
    }

    @Test
    void interfaceExportsBySystem() {
        // Exact fixture system codes: the disposable DB accumulates
        // fixture rows across runs, so conventional substrings
        // ('peach') are only asserted as lower bounds.
        var peach = run(interfaceExports,
                Map.of("system", "PEACH-TEST-" + suffix));
        rows(1, peach, "exports peach");
        Map<String, Object> row = peach.rows().get(0);
        assertEquals("PEACH-TEST-" + suffix, row.get("systemCode"));
        assertEquals("customer_payment", row.get("entityType"));
        assertEquals("tblPayments", row.get("externalTable"));
        assertEquals("TP-1", row.get("externalId"));
        num(String.valueOf(cp1Id), row.get("localId"), "local id");

        var qb = run(interfaceExports,
                Map.of("system", "QB-TEST-" + suffix));
        rows(1, qb, "exports qb");
        assertEquals("work_order", qb.rows().get(0).get("entityType"));

        rows(1, run(interfaceExports,
                Map.of("system", "PEACH-TEST-" + suffix,
                        "entityType", "customer_payment")),
                "exports + entity");
        rows(0, run(interfaceExports,
                Map.of("system", "no-such-system-xyz")),
                "exports miss");
        assertTrue(run(interfaceExports, Map.of("system", "peach"))
                .totalCount() >= 1, "exports peach convention");
        assertTrue(run(interfaceExports, Map.of()).totalCount() >= 2,
                "exports all");
    }

    @Test
    void orderFormLines() {
        var r = run(orderForm, Map.of());
        rows(1, r, "order-form");
        Map<String, Object> row = r.rows().get(0);
        assertEquals("TPOF-" + suffix, row.get("poNumber"));
        assertEquals(vendorName, row.get("vendorName"));
        num("10", row.get("quantityOrdered"), "qty");
        num("3.50", row.get("unitCost"), "unit cost");
        num("35.00", row.get("lineTotal"), "line total");

        rows(1, run(orderForm, Map.of("po", "TPOF-" + suffix)),
                "order-form by number");
        rows(1, run(orderForm, Map.of("po", String.valueOf(poId))),
                "order-form by id");
        rows(1, run(orderForm, Map.of("vendor", vendorName)),
                "order-form by vendor name");
        rows(0, run(orderForm, Map.of("vendor", "no-such-vendor-xyz")),
                "order-form vendor miss");
    }

    @Test
    void paymentMethodsSummary() {
        var r = run(paymentMethods, Map.of());
        rows(2, r, "payment-methods");
        Map<String, Object> receipt = rowBy(r.rows(), "direction",
                "RECEIPT");
        assertEquals("CASH", receipt.get("paymentMethod"));
        num("1", receipt.get("paymentCount"), "receipt count");
        num("40.00", receipt.get("totalAmount"), "receipt total");
        Map<String, Object> payment = rowBy(r.rows(), "direction",
                "PAYMENT");
        assertEquals("CHECK", payment.get("paymentMethod"));
        num("35.00", payment.get("totalAmount"), "payment total");

        rows(1, run(paymentMethods, Map.of("method", "CASH")),
                "payment-methods method filter");

        var dated = paymentMethods.execute(new ReportService.ReportParams(
                LocalDate.now(), null, Map.of(), 0, 100, "", "asc"));
        rows(2, dated, "payment-methods dated");
    }

    @Test
    void preferencesAndGlRollup() {
        var p = run(preferences, Map.of());
        rows(1, p, "preferences");
        assertEquals(shopName, p.rows().get(0).get("shopName"));
        assertEquals("USD", p.rows().get(0).get("currencyCode"));

        // GL trial balance detail: the fixture entry only.
        var detail = run(glTrialBalance, Map.of());
        rows(3, detail, "gl detail");
        num("30.00", rowBy(detail.rows(), "accountCode",
                "GLC1-" + suffix).get("debit"), "child1 debit");
        num("50.00", rowBy(detail.rows(), "accountCode",
                "3020").get("credit"), "revenue credit");

        // parent rollup: children fold into the parent account.
        var parent = run(glTrialBalance, Map.of("rollup", "parent"));
        rows(2, parent, "gl parent rollup");
        Map<String, Object> parentRow = rowBy(parent.rows(), "accountCode",
                "GLP-" + suffix);
        num("50.00", parentRow.get("debit"), "parent debit");
        num("0.00", parentRow.get("credit"), "parent credit");

        // type rollup: asset vs revenue.
        var type = run(glTrialBalance, Map.of("rollup", "type"));
        rows(2, type, "gl type rollup");
        Map<String, Object> assetRow = rowBy(type.rows(), "accountCode",
                "asset");
        num("50.00", assetRow.get("debit"), "asset rollup debit");
        Map<String, Object> revenueRow = rowBy(type.rows(), "accountCode",
                "revenue");
        num("50.00", revenueRow.get("credit"), "revenue rollup credit");

        assertThrows(ErrsException.Validation.class,
                () -> run(glTrialBalance, Map.of("rollup", "bogus")));
    }

    @Test
    void arDetailAging() {
        var r = run(arAging, Map.of());
        rows(2, r, "ar-aging-detail");

        Map<String, Object> inv1 = rowBy(r.rows(), "invoiceNumber",
                "INVP1-" + suffix);
        // Days outstanding is DATEDIFF against the DB clock, which may
        // run a day ahead of the JVM fixture date: allow 0..1.
        assertTrue(((Number) inv1.get("daysOutstanding")).intValue()
                >= 0
                && ((Number) inv1.get("daysOutstanding")).intValue() <= 1,
                "inv1 days");
        num("155.00", inv1.get("totalAmount"), "inv1 total");
        num("40.00", inv1.get("allocated"), "inv1 allocated");
        num("115.00", inv1.get("balanceDue"), "inv1 balance");
        assertEquals("0-30", inv1.get("bucket"));

        Map<String, Object> inv2 = rowBy(r.rows(), "invoiceNumber",
                "INVP2-" + suffix);
        assertTrue(((Number) inv2.get("daysOutstanding")).intValue()
                >= 40
                && ((Number) inv2.get("daysOutstanding")).intValue() <= 41,
                "inv2 days");
        num("25.00", inv2.get("balanceDue"), "inv2 balance");
        assertEquals("31-60", inv2.get("bucket"));

        rows(1, run(arAging, Map.of("bucket", "31-60")), "aging bucket");
        rows(1, run(arAging, Map.of("customer",
                String.valueOf(env.handles().customerId()))),
                "aging customer id");
        rows(1, run(arAging, Map.of("customer", "TEST PROFIT B")),
                "aging customer name");

        var dated = arAging.execute(new ReportService.ReportParams(
                LocalDate.now().minusDays(5), null, Map.of(), 0, 100,
                "", "asc"));
        rows(1, dated, "aging dated");

        assertThrows(ErrsException.Validation.class,
                () -> run(arAging, Map.of("bucket", "bogus")));
    }

    @Test
    void legacyNameCoverageRegister() {
        // The exact 27 legacy names from the campaign gap list.
        Set<String> expected = Set.of(
                "rptProfitDetail", "rptProfitDetailAlt",
                "rptProfitComCustomerList", "rptProfitLCustomerList",
                "rptProfitLabels4145", "rptProfitLabels5160",
                "rptProfitLabels5163",
                "rptProfitLLabels4145", "rptProfitLLabels5160",
                "rptProfitLLabels5163",
                "rptProfitPostcards4167", "rptProfitPostcards4169",
                "rptProfitPostcards5389",
                "rptProfitLPostcards4167", "rptProfitLPostcards4169",
                "rptProfitLPostcards5389",
                "rptMTDSalesTotals", "rptQTDSalesTotals",
                "rptYTDSalesTotals",
                "rptSentToPeach", "rptSentToQB",
                "rptOrderForm", "rptPaymentMethodsSub",
                "rptPreferences", "rptPreferences1",
                "rptGLTrialBalanceAccountRollup", "rptARDetailAging");
        assertEquals(27, expected.size(), "gap list size");

        List<ReportFamily> families = List.of(
                profitDetail, profitCustList, labelsPostcards,
                salesTotals, interfaceExports, orderForm, paymentMethods,
                preferences, glTrialBalance, arAging);
        Set<String> actual = new HashSet<>();
        for (ReportFamily f : families) {
            actual.addAll(f.legacyReportNames());
        }
        // gl-trial-balance additionally carries the pre-existing
        // rptGLTrialBalance legacy name (not part of this gap list).
        expected = new HashSet<>(expected);
        expected.add("rptGLTrialBalance");
        assertEquals(expected, actual, "legacy name coverage");

        // report ids match the matrix ERRS ids (route slugs).
        assertEquals("profit-detail", profitDetail.reportId());
        assertEquals("profit-cust-list", profitCustList.reportId());
        assertEquals("profit-labels-postcards",
                labelsPostcards.reportId());
        assertEquals("sales-totals", salesTotals.reportId());
        assertEquals("interface-exports", interfaceExports.reportId());
        assertEquals("order-form", orderForm.reportId());
        assertEquals("payment-methods-sub", paymentMethods.reportId());
        assertEquals("preferences", preferences.reportId());
        assertEquals("gl-trial-balance", glTrialBalance.reportId());
        assertEquals("ar-aging-detail", arAging.reportId());

        // categories match the matrix.
        assertEquals("Marketing", profitDetail.category());
        assertEquals("Marketing", profitCustList.category());
        assertEquals("Marketing", labelsPostcards.category());
        assertEquals("System", salesTotals.category());
        assertEquals("System", interfaceExports.category());
        assertEquals("AP", orderForm.category());
        assertEquals("System", paymentMethods.category());
        assertEquals("System", preferences.category());
        assertEquals("GL", glTrialBalance.category());
        assertEquals("AR", arAging.category());
    }

    @AfterEach
    void closeFixtures() throws Exception {
        // fx-fix-fixture-hygiene: env closure first, then this class's
        // tracked global planters — the two fixture customers (the
        // 'Profit'/'Person' row leaked ~370 times before), the test
        // vehicle and the labor code.
        TestEnv.closeAll(env);
        TestEnv.deleteCustomerFixtures(ds, business2Id, personId);
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM asset_customer_links WHERE"
                    + " asset_id = ?", assetId);
            EngineDb.exec(c, "DELETE FROM assets WHERE asset_id = ?",
                    assetId);
            EngineDb.exec(c, "DELETE FROM canned_job_lines WHERE"
                    + " labor_code_id = ?", laborCodeId);
            EngineDb.exec(c, "DELETE FROM labor_prices WHERE"
                    + " labor_code_id = ?", laborCodeId);
            EngineDb.exec(c, "DELETE FROM labor_codes WHERE"
                    + " labor_code_id = ?", laborCodeId);
        }
    }
}
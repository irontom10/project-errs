package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.ar.ArAgingSummaryReport;
import net.errs.internal.reports.ar.ArCustomerStatementsReport;
import net.errs.internal.reports.customers.CustomerSourceReport;
import net.errs.internal.reports.customers.CustomerTypeReport;
import net.errs.internal.reports.inventory.InventorySingleRoReport;
import net.errs.internal.reports.marketing.CustomerListReport;
import net.errs.internal.reports.marketing.CustomerPostcardsReport;
import net.errs.internal.reports.marketing.MailingLabelsReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * Live-audit fixes for the eight broken AR/Marketing/Customers/
 * Inventory report families. Every family executes against a fresh
 * disposable shop seeded with a known fixture set; exact row counts
 * and money values prove both correctness and shop isolation:
 *
 * <ul>
 *   <li>ar-aging-summary / ar-statements — the SUM(bare subquery)
 *       syntax error is gone; buckets/allocated payments match the
 *       fixture invoices; a second shop's issued invoice and a void
 *       invoice must not leak in; from/to windows narrow issued_on.</li>
 *   <li>cust-type / cust-source — group by the migrated
 *       customer_kind (legacy TypeID/SourceID unmigrated); spend is
 *       shop-scoped, so the second shop's invoice must not leak.</li>
 *   <li>customer-list / mailing-labels / marketing-postcards — one
 *       row per customer (primary contact / billing-preferred address
 *       scalar subqueries, no fan-out); primary beats older
 *       secondary contact, billing beats older service address.</li>
 *   <li>inventory-single-ro — the by-design part+wo Validation
 *       (400) is kept; valid filters (numeric ids AND part
 *       number/work-order number) return the part line plus its
 *       movements; a second shop's same-numbered WO must not leak.</li>
 * </ul>
 */
class EngineReportsArMktFixTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final ReportService reports = new ReportService(new EngineHolder(
            ds, shop, new StandardEnvironment(), "ALLOW", "ON_GROSS"));

    private final String suffix =
            UUID.randomUUID().toString().substring(0, 8);

    private final ArAgingSummaryReport agingSummary =
            new ArAgingSummaryReport(reports);
    private final ArCustomerStatementsReport statements =
            new ArCustomerStatementsReport(reports);
    private final CustomerSourceReport custSource =
            new CustomerSourceReport(reports);
    private final CustomerTypeReport custType =
            new CustomerTypeReport(reports);
    private final CustomerListReport customerList =
            new CustomerListReport(reports);
    private final MailingLabelsReport mailingLabels =
            new MailingLabelsReport(reports);
    private final CustomerPostcardsReport postcards =
            new CustomerPostcardsReport(reports);
    private final InventorySingleRoReport singleRo =
            new InventorySingleRoReport(reports);

    private long shop2Id;
    private long custTypePId;
    private long custTypeBId;
    private long custStmtId;
    private long custList2Id;
    private long wo1Id;
    private long wo2Id;
    private long wp1Id;
    private String partNumber;
    private final String woNumber = "TISO-" + suffix;
    /** DB server date — fixtures stamp DB NOW()/CURDATE(), so date
     *  assertions anchor here (container UTC vs host EST skew). */
    private LocalDate dbToday;

    @BeforeEach
    void seed() throws Exception {
        TestEnv.Handles h = env.handles();
        try (Connection c = ds.getConnection()) {
            dbToday = EngineDb.querySingle(c, "SELECT CURDATE()",
                    rs -> ((java.sql.Date) rs.getObject(1)).toLocalDate());
            partNumber = EngineDb.querySingle(c,
                    "SELECT part_number FROM parts WHERE part_id = ?",
                    rs -> rs.getString(1), h.partStockId());

            // Second shop: isolation traps below.
            shop2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES (?, 'USD')", "TEST SHOP2 " + suffix);

            // The TestEnv customer is renamed to carry this run's
            // suffix so the q filter pins exact counts on the shared
            // disposable DB (the row is this run's own fixture).
            // customer_type/customer_source are the real legacy
            // TypeID/SourceID columns (migration 006): the cust-type/
            // cust-source reports group by them, so the fixtures must
            // populate them (kind alone would group to nothing).
            EngineDb.exec(c,
                    "UPDATE customers SET company_name = ?,"
                    + " customer_type = 'business', customer_source ="
                    + " 'business' WHERE customer_id = ?",
                    "TEST ARME-ENV " + suffix, h.customerId());

            custTypePId = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, customer_type,"
                    + " customer_source, company_name)"
                    + " VALUES ('person', 'person', 'person', ?)",
                    "TEST ARME-P " + suffix);
            custTypeBId = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, customer_type,"
                    + " customer_source, company_name)"
                    + " VALUES ('business', 'business', 'business', ?)",
                    "TEST ARME-B " + suffix);
            custStmtId = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, customer_type,"
                    + " customer_source, company_name)"
                    + " VALUES ('business', 'business', 'business', ?)",
                    "TEST ARME-S " + suffix);
            custList2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, customer_type,"
                    + " customer_source, company_name)"
                    + " VALUES ('business', 'business', 'business', ?)",
                    "TEST ARME-L " + suffix);

            // Contacts: env customer has a single non-primary contact
            // (oldest-contact fallback); list2 has an older secondary
            // and a newer primary — the primary must win.
            EngineDb.exec(c, "INSERT INTO customer_contacts (customer_id,"
                    + " name, phone, email, is_primary) VALUES (?, ?,"
                    + " ?, ?, 0)",
                    h.customerId(), "Env Contact",
                    "ARME-E-ENV-" + suffix, "env@contact.invalid");
            EngineDb.exec(c, "INSERT INTO customer_contacts (customer_id,"
                    + " name, phone, email, is_primary) VALUES (?, ?,"
                    + " ?, ?, 0)",
                    custList2Id, "L2 Secondary",
                    "ARME-L-SECONDARY-" + suffix, "l2s@contact.invalid");
            EngineDb.exec(c, "INSERT INTO customer_contacts (customer_id,"
                    + " name, phone, email, is_primary) VALUES (?, ?,"
                    + " ?, ?, 1)",
                    custList2Id, "L2 Primary",
                    "ARME-L-PRIMARY-" + suffix, "l2p@contact.invalid");

            // Addresses: env customer has only a service address
            // (billing-preferred falls back to it); list2 has an
            // older service and a newer billing address — billing wins.
            EngineDb.exec(c, "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, address_line1, city, region,"
                    + " postal_code) VALUES (?, 'service', ?,"
                    + " 'SERVICEVILLE', 'TS', '33333')",
                    h.customerId(), "ARME-ENV-SVC-" + suffix);
            EngineDb.exec(c, "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, address_line1, city, region,"
                    + " postal_code) VALUES (?, 'service', ?,"
                    + " 'L2SERVICEVILLE', 'TS', '55555')",
                    custList2Id, "ARME-L-SVC-" + suffix);
            EngineDb.exec(c, "INSERT INTO customer_addresses (customer_id,"
                    + " address_kind, address_line1, city, region,"
                    + " postal_code) VALUES (?, 'billing', ?,"
                    + " 'BILLINGVILLE', 'TS', '44444')",
                    custList2Id, "ARME-L-BILL-" + suffix);

            // AR fixtures. invA: env customer, issued today, 40.00 of
            // a 100.00 invoice allocated. invB: stmt customer, 45d
            // ago, 200.00 unpaid. invC: stmt customer, 120d ago,
            // fully allocated. invV: void (must never appear). invX:
            // second shop (isolation trap). invB2: custTypeB spend in
            // the running shop; invB2X: same customer, second shop
            // (isolation trap for shop-scoped totalSpent).
            long invA = invoice(c, h.shopId(), h.customerId(),
                    "ARME-A-" + suffix, "issued", "CURDATE()", 100.00);
            long cpA = TestEnv.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at)"
                    + " VALUES (?, ?, 'receipt', 'CASH', 40.00, NOW())",
                    h.shopId(), h.customerId());
            EngineDb.exec(c, "INSERT INTO customer_payment_allocations"
                    + " (customer_payment_id, invoice_id, customer_id,"
                    + " amount) VALUES (?, ?, ?, 40.00)",
                    cpA, invA, h.customerId());
            invoice(c, h.shopId(), custStmtId, "ARME-B-" + suffix,
                    "issued", "DATE_SUB(CURDATE(), INTERVAL 45 DAY)",
                    200.00);
            long invC = invoice(c, h.shopId(), custStmtId,
                    "ARME-C-" + suffix, "issued",
                    "DATE_SUB(CURDATE(), INTERVAL 120 DAY)", 50.00);
            long cpC = TestEnv.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at)"
                    + " VALUES (?, ?, 'receipt', 'CASH', 50.00, NOW())",
                    h.shopId(), custStmtId);
            EngineDb.exec(c, "INSERT INTO customer_payment_allocations"
                    + " (customer_payment_id, invoice_id, customer_id,"
                    + " amount) VALUES (?, ?, ?, 50.00)",
                    cpC, invC, custStmtId);
            invoice(c, h.shopId(), h.customerId(), "ARME-V-" + suffix,
                    "void", "CURDATE()", 500.00);
            invoice(c, shop2Id, h.customerId(), "ARME-X-" + suffix,
                    "issued", "CURDATE()", 999.00);
            invoice(c, h.shopId(), custTypeBId, "ARME-B2-" + suffix,
                    "issued", "CURDATE()", 70.00);
            invoice(c, shop2Id, custTypeBId, "ARME-B2X-" + suffix,
                    "issued", "CURDATE()", 999.00);

            // Single-RO fixtures: wo1 in the running shop with one
            // part line + one linked movement; wo2 in the SECOND shop
            // carries the SAME work_order_number (the unique key is
            // per shop) and the same part with a different movement —
            // a shop-scoping leak would double the rows and break the
            // quantity assertions.
            wo1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at) VALUES (?, ?,"
                    + " ?, 'completed', NOW())",
                    woNumber, h.shopId(), h.customerId());
            wo2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at) VALUES (?, ?,"
                    + " ?, 'completed', NOW())",
                    woNumber, shop2Id, h.customerId());
            wp1Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " unit_cost, taxable) VALUES (?, ?, 1, ?, 2, 10.00,"
                    + " 4.00, 1)", wo1Id, h.partStockId(),
                    "ARME single-ro part");
            TestEnv.insertReturnKey(c,
                    "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " work_order_part_id, occurred_at) VALUES (?, ?,"
                    + " -2, 'sale', ?, NOW())",
                    h.partStockId(), h.locationId(), wp1Id);
            long wp2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " unit_cost, taxable) VALUES (?, ?, 1, ?, 2, 10.00,"
                    + " 4.00, 1)", wo2Id, h.partStockId(),
                    "ARME single-ro part");
            TestEnv.insertReturnKey(c,
                    "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " work_order_part_id, occurred_at) VALUES (?, ?,"
                    + " -3, 'sale', ?, NOW())",
                    h.partStockId(), h.locationId(), wp2Id);
        }
    }

    private long invoice(Connection c, long shopId, long customerId,
            String number, String status, String issuedOnExpr,
            double total) throws Exception {
        return TestEnv.insertReturnKey(c,
                "INSERT INTO invoices (shop_id, customer_id, invoice_number,"
                + " status, issued_on, total_amount) VALUES (?, ?, ?,"
                + " ?, " + issuedOnExpr + ", ?)",
                shopId, customerId, number, status, total);
    }

    private ReportService.ReportResult run(ReportFamily family,
            Map<String, Object> filters) {
        return family.execute(new ReportService.ReportParams(
                null, null, filters, 0, 100, "", "asc"));
    }

    private ReportService.ReportResult dated(ReportFamily family,
            LocalDate from, LocalDate to, Map<String, Object> filters) {
        return family.execute(new ReportService.ReportParams(
                from, to, filters, 0, 100, "", "asc"));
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

    private Map<String, Object> rowBy(ReportService.ReportResult result,
            String key, String value, String what) {
        return result.rows().stream()
                .filter(x -> value.equals(x.get(key)))
                .findFirst().orElseThrow(() -> new AssertionError(
                        what + ": no row with " + key + "=" + value));
    }

    @Test
    void agingSummaryBucketsAndIsolation() {
        // Buckets from the fixtures: invA + invB2 today (0-30, 40.00
        // allocated across both), invB 45d (31-60, unpaid), invC 120d
        // (90+, fully allocated). The void invoice and the second
        // shop's issued invoices must not appear: exactly 3 rows.
        var r = run(agingSummary, Map.of());
        rows(3, r, "aging summary");
        Map<String, Object> b0 = rowBy(r, "agingBucket", "0-30", "bucket");
        num("2", b0.get("invoiceCount"), "0-30 count");
        num("170.00", b0.get("totalAmount"), "0-30 total");
        num("40.00", b0.get("totalPaid"), "0-30 paid");
        num("130.00", b0.get("balance"), "0-30 balance");
        Map<String, Object> b31 = rowBy(r, "agingBucket", "31-60",
                "bucket");
        num("200.00", b31.get("totalAmount"), "31-60 total");
        num("0.00", b31.get("totalPaid"), "31-60 paid");
        num("200.00", b31.get("balance"), "31-60 balance");
        Map<String, Object> b90 = rowBy(r, "agingBucket", "90+",
                "bucket");
        num("50.00", b90.get("totalAmount"), "90+ total");
        num("50.00", b90.get("totalPaid"), "90+ paid");
        num("0.00", b90.get("balance"), "90+ balance");

        // Dated window (last 100 days): invC (120d) drops out.
        var dated = dated(agingSummary, dbToday.minusDays(100),
                dbToday, Map.of());
        rows(2, dated, "aging summary dated");
    }

    @Test
    void statementsRowsPaymentsAndFilters() {
        // issued+paid invoices of the running shop: invA, invB, invC,
        // invB2 (the cust-type spend fixture).
        var r = run(statements, Map.of());
        rows(4, r, "statements");
        Map<String, Object> invA = rowBy(r, "invoiceNumber",
                "ARME-A-" + suffix, "statement row");
        num("100.00", invA.get("totalAmount"), "invA total");
        num("40.00", invA.get("paidAmount"), "invA paid");
        num("60.00", invA.get("balance"), "invA balance");
        assertEquals(dbToday.toString(), invA.get("issuedOn").toString(),
                "invA issued date");

        // Single-customer variant (rptARCustStateSingle): numeric id.
        rows(2, run(statements, Map.of("customer",
                String.valueOf(custStmtId))), "statements by customer id");
        // Name search form.
        rows(2, run(statements, Map.of("customer", "TEST ARME-S")),
                "statements by customer name");
        // Dated window: invC (120d) drops out.
        rows(3, dated(statements, dbToday.minusDays(100), dbToday,
                Map.of()), "statements dated");
    }

    @Test
    void custTypeGroupsByMigratedKind() {
        // Legacy TypeID migrated to customers.customer_type (006):
        // the report groups by that real column. q pins this run's
        // five fixture customers: 4 business + 1 person. totalSpent
        // is shop-scoped: the second shop's 999.00 invoices and the
        // void invoice must not leak in.
        var r = run(custType, Map.of("q", suffix));
        rows(2, r, "cust type");
        Map<String, Object> business = rowBy(r, "customerType",
                "business", "business group");
        num("4", business.get("customerCount"), "business count");
        // invA 100 + invB 200 + invC 50 + invB2 70 = 420.00
        num("420.00", business.get("totalSpent"), "business spend");
        Map<String, Object> person = rowBy(r, "customerType",
                "person", "person group");
        num("1", person.get("customerCount"), "person count");
        num("0.00", person.get("totalSpent"), "person spend");

        // Numeric q matches a single customer id.
        rows(1, run(custType, Map.of("q", String.valueOf(custTypePId))),
                "cust type by id");
    }

    @Test
    void custSourceDocumentsUnmigratedSourceGap() {
        // Legacy SourceOfCustomer migrated to customers.customer_source
        // (006): the family groups by that column, same figures as
        // cust-type — spend shop-scoped, second-shop invoices out.
        var r = run(custSource, Map.of("q", suffix));
        rows(2, r, "cust source");
        Map<String, Object> business = rowBy(r, "source",
                "business", "business group");
        num("4", business.get("customerCount"), "business count");
        num("420.00", business.get("totalSpent"), "business spend");
        Map<String, Object> person = rowBy(r, "source",
                "person", "person group");
        num("1", person.get("customerCount"), "person count");
        num("0.00", person.get("totalSpent"), "person spend");
    }

    @Test
    void customerListOneRowPerCustomer() {
        // Five fixture customers; the old all-contacts x all-addresses
        // join fanned out — exact counts prove one row per customer.
        var r = run(customerList, Map.of("q", suffix));
        rows(5, r, "customer list");
        // env customer: single non-primary contact (fallback),
        // service-address-only (city fallback).
        Map<String, Object> envRow = rowBy(r, "companyName",
                "TEST ARME-ENV " + suffix, "env row");
        assertEquals("Env Contact", envRow.get("name"),
                "legacy Name column = contact name");
        assertEquals("ARME-E-ENV-" + suffix, envRow.get("home"),
                "env contact phone");
        assertEquals("", envRow.get("office"),
                "no second contact: Office stays empty");
        assertTrue(String.valueOf(envRow.get("cityStateZip"))
                .contains("SERVICEVILLE"),
                "env service-address city");
        // list2: the PRIMARY contact beats the older secondary; the
        // billing address beats the older service address.
        Map<String, Object> list2 = rowBy(r, "companyName",
                "TEST ARME-L " + suffix, "list2 row");
        assertEquals("ARME-L-PRIMARY-" + suffix, list2.get("home"),
                "primary contact wins");
        assertEquals("ARME-L-SECONDARY-" + suffix, list2.get("office"),
                "second contact feeds the Office column");
        assertTrue(String.valueOf(list2.get("cityStateZip"))
                .contains("BILLINGVILLE"),
                "billing address wins");
    }

    @Test
    void mailingLabelsAndPostcardsUseBillingAddress() {
        var labels = run(mailingLabels, Map.of("q", suffix));
        rows(5, labels, "mailing labels");
        Map<String, Object> envLabel = rowBy(labels, "companyName",
                "TEST ARME-ENV " + suffix, "env label");
        assertEquals("ARME-ENV-SVC-" + suffix, envLabel.get("address1"),
                "env fallback address");
        assertEquals("SERVICEVILLE", envLabel.get("city"),
                "env label city");
        assertEquals("33333", envLabel.get("postalCode"),
                "env label postal");
        Map<String, Object> list2Label = rowBy(labels, "companyName",
                "TEST ARME-L " + suffix, "list2 label");
        assertEquals("ARME-L-BILL-" + suffix, list2Label.get("address1"),
                "billing address wins on labels");
        assertEquals("BILLINGVILLE", list2Label.get("city"),
                "list2 label city");
        assertEquals("44444", list2Label.get("postalCode"),
                "list2 label postal");

        var cards = run(postcards, Map.of("q", suffix));
        rows(5, cards, "postcards");
        Map<String, Object> list2Card = rowBy(cards, "companyName",
                "TEST ARME-L " + suffix, "list2 postcard");
        assertEquals("ARME-L-BILL-" + suffix, list2Card.get("address1"),
                "billing address wins on postcards");
        assertEquals("44444", list2Card.get("postalCode"),
                "list2 postcard postal");
    }

    @Test
    void singleRoRequiresFiltersAndReturnsLineAndMovements() {
        // By-design Validation (400): part and wo are required.
        assertThrows(ErrsException.Validation.class,
                () -> run(singleRo, Map.of()));
        assertThrows(ErrsException.Validation.class,
                () -> run(singleRo, Map.of("part", "1")));
        assertThrows(ErrsException.Validation.class,
                () -> run(singleRo, Map.of("wo", "1")));
        assertThrows(ErrsException.Validation.class,
                () -> run(singleRo, Map.of("part", "  ", "wo", "1")));

        // Numeric ids: one part line + its linked movement.
        var r = run(singleRo, Map.of("part", String.valueOf(
                env.handles().partStockId()),
                "wo", String.valueOf(wo1Id)));
        rows(1, r, "single ro numeric");
        Map<String, Object> row = r.rows().get(0);
        num("1", row.get("lineNumber"), "line number");
        assertEquals("ARME single-ro part", row.get("description"),
                "description");
        num("2", row.get("quantity"), "quantity");
        num("10.00", row.get("unitPrice"), "unit price");
        num("4.00", row.get("unitCost"), "unit cost");
        num("20.00", row.get("extPrice"), "ext price");
        num("8.00", row.get("extCost"), "ext cost");
        assertEquals("sale", row.get("movementKind"), "movement kind");
        num("-2", row.get("quantityChange"), "movement qty");
        assertEquals(dbToday.toString(), row.get("occurredOn").toString(),
                "movement date");

        // Text form: part number + work-order number. The second
        // shop carries the SAME work-order number — shop scoping must
        // keep its line (movement qty -3) out.
        var text = run(singleRo, Map.of("part", partNumber, "wo",
                woNumber));
        rows(1, text, "single ro text form");
        num("-2", text.rows().get(0).get("quantityChange"),
                "text-form movement qty");

        // A part with no line on the WO yields nothing.
        rows(0, run(singleRo, Map.of(
                "part", String.valueOf(env.handles().partNonStockId()),
                "wo", String.valueOf(wo1Id))), "single ro no line");
    }

    @Test
    void legacyNameCoverageRegister() {
        List<ReportFamily> families = List.of(agingSummary, statements,
                custSource, custType, customerList, mailingLabels,
                postcards, singleRo);
        Set<String> covered = new LinkedHashSet<>();
        for (ReportFamily f : families) {
            covered.addAll(f.legacyReportNames());
        }
        // Exactly the 15 legacy names in scope, no duplicates.
        assertEquals(Set.of(
                "rptARSummaryAging",
                "rptARCustomerStatements", "rptARCustStateSingle",
                "rptCustSource", "rptCustType",
                "rptCustomersSub", "rptCustomersSub3",
                "rptCustomerSubAlt", "rptCustomerSubAlt3",
                "rptCustomerSubCustom", "rptCustomerSubCustomAlt",
                "rptMailingLabels",
                "rptCustomerPostCards4167", "rptCustomerPostcards5389",
                "rptInventorySingleROPartHist"), covered);
        assertEquals(15, covered.size(), "no duplicate legacy coverage");
        assertEquals(List.of("ar-aging-summary", "ar-statements",
                "cust-source", "cust-type", "customer-list",
                "mailing-labels", "marketing-postcards",
                "inventory-single-ro"),
                families.stream().map(ReportFamily::reportId).toList(),
                "report ids match the matrix ERRS routes");
    }

    @AfterEach
    void closeFixtures() {
        // fx-fix-fixture-hygiene: env closure first (env shop + env
        // customer), then this class's own planters — the second shop
        // and the four fixture customers (their invoices/WOs/payments
        // live in the two shops and are already closed).
        TestEnv.closeAll(env);
        TestEnv.deleteShopFixtures(ds, shop2Id);
        TestEnv.deleteCustomerFixtures(ds, custTypePId, custTypeBId,
                custStmtId, custList2Id);
    }
}
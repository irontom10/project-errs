package net.errs.portable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

/**
 * fx-portable-reports-populated: launch the portable profile on
 * --experiment, seed a representative dataset THROUGH THE APP'S POST
 * ENDPOINTS ONLY, render EVERY report family (JSON API + HTML page
 * view), and ground-truth every zero-row family against independent
 * SQL before calling anything a defect. Zero rows are not a bug by
 * default (QA-5 precedent): the known legitimate empties here are
 * interface-exports (external_record_links is written only by
 * AutosImport — no app POST path) and core-usage (all four addPart
 * call sites pass null/zero core charge), plus the default-window
 * inventory-stale (every movement is today; nothing idle 365 days).
 */
class PortableReportsPopulatedTest {

    @TempDir
    Path dir;
    private final String token = UUID.randomUUID().toString();
    private final ObjectMapper json = new ObjectMapper();

    private URI base;
    private HttpClient browser;
    private DataSource dataSource;

    // seeded ids (looked up by natural key after the POSTs)
    private long c1, c2, c3, v1, v2, e1, e2, lc1, lc2, cat,
            p1, p2, p3, a1, a2, wa, wb, wc, wd, ec, cj1, ba1,
            inv, bill, pay;

    // rendered row counts per family id (JSON API)
    private final Map<String, Integer> apiRows = new LinkedHashMap<>();
    private final Set<String> pageOk = new LinkedHashSet<>();
    private int defaultStaleRows = -1;

    // ------------------------------------------------------------------
    // harness (same shape as EngineOnboardingTest)
    // ------------------------------------------------------------------

    private ServletWebServerApplicationContext launch() {
        var app = new SpringApplication(ErrsApplication.class);
        var context = (ServletWebServerApplicationContext) app.run(
                "--spring.profiles.active=portable",
                "--server.address=127.0.0.1", "--server.port=0",
                "--errs.open-browser=false",
                "--errs.setup-token=" + token,
                "--bookshelf.path=" + dir.resolve("books"),
                "--bookshelf.preview-cache.path=" + dir.resolve("cache"),
                "--experiment");
        base = URI.create("http://127.0.0.1:"
                + context.getWebServer().getPort());
        browser = HttpClient.newBuilder()
                .cookieHandler(new CookieManager()).build();
        dataSource = context.getBean(DataSource.class);
        return context;
    }

    private HttpResponse<String> send(String path, String type,
                                      byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null) {
            request.header("Content-Type", type)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        }
        return browser.send(request.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getResp(String path) throws Exception {
        return send(path, null, null);
    }

    private String get(String path) throws Exception {
        var response = getResp(path);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private String csrf(String html) {
        var match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private HttpResponse<String> post(String path, String fields)
            throws Exception {
        return send(path, "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8));
    }

    private String location(HttpResponse<String> response) {
        return response.headers().firstValue("location").orElseThrow();
    }

    /** Form POST that must redirect (302); returns the Location. */
    private String post302(String path, String fields) throws Exception {
        var result = post(path, fields);
        assertEquals(302, result.statusCode(),
                path + " -> " + result.statusCode() + " " + result.body());
        return location(result);
    }

    private String setup() throws Exception {
        String fields = "_csrf=" + csrf(get("/setup"))
                + "&username=test&shopName=TestShop"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        String csrf = csrf(prompt);
        assertEquals(302,
                post("/setup/import/skip", "_csrf=" + csrf).statusCode());
        // Return the ready "_csrf=<token>" prefix: every form POST
        // below concatenates it with "&field=value" pairs.
        return "_csrf=" + csrf(get("/"));
    }

    // ------------------------------------------------------------------
    // SQL ground truth (same JVM as the app: the in-memory H2 is
    // reachable through the context DataSource)
    // ------------------------------------------------------------------

    private long count(String sql) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), sql);
            return rs.getLong(1);
        }
    }

    private long id(String sql) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), "no row for: " + sql);
            return rs.getLong(1);
        }
    }

    // ------------------------------------------------------------------
    // seeding — every row below is created through an app POST
    // ------------------------------------------------------------------

    private void seed(String csrf) throws Exception {
        LocalDate today = LocalDate.now();
        String todayS = today.toString();
        String tomorrowS = today.plusDays(1).toString();
        String beginS = today.minusDays(30).toString();
        String endS = today.plusDays(1).toString();

        // customers (+ contacts, addresses)
        post302("/customers", csrf + "&customerKind=business"
                + "&companyName=QA-Rep Fleet One&customerType=FLEET"
                + "&customerSource=REFERRAL");
        post302("/customers", csrf + "&customerKind=business"
                + "&companyName=QA-Rep Business Two"
                + "&customerType=RETAIL&customerSource=WALK-IN");
        post302("/customers", csrf + "&customerKind=person"
                + "&firstName=QA-Rep&lastName=Retail Three&taxExempt=true");
        c1 = id("SELECT customer_id FROM customers"
                + " WHERE company_name='QA-Rep Fleet One'");
        c2 = id("SELECT customer_id FROM customers"
                + " WHERE company_name='QA-Rep Business Two'");
        c3 = id("SELECT customer_id FROM customers"
                + " WHERE last_name='Retail Three'");
        post302("/customers/" + c1 + "/contacts", csrf
                + "&name=QA Contact One&roleName=Manager"
                + "&email=qa-one@example.test&phone=555-0101");
        post302("/customers/" + c1 + "/contacts", csrf
                + "&name=QA Contact Two&email=qa-two@example.test"
                + "&phone=555-0102");
        post302("/customers/" + c2 + "/contacts", csrf
                + "&name=QA Contact Three&email=qa-three@example.test");
        post302("/customers/" + c1 + "/addresses", csrf
                + "&line1=1 QA Way&kind=billing&city=Qatown"
                + "&region=QA&postal=10001&country=US");

        // vendors
        post302("/vendors", csrf + "&vendorCode=QAV1"
                + "&name=QA-Rep Vendor One&contactName=QA Vendor One"
                + "&phone=555-0201&email=vendor-one@example.test"
                + "&active=on");
        post302("/vendors", csrf + "&vendorCode=QAV2"
                + "&name=QA-Rep Vendor Two&active=on");
        v1 = id("SELECT vendor_id FROM vendors"
                + " WHERE vendor_code='QAV1'");
        v2 = id("SELECT vendor_id FROM vendors"
                + " WHERE vendor_code='QAV2'");

        // employees
        post302("/employees", csrf + "&code=QATECH1&firstName=QA"
                + "&lastName=Tech One&hireDate=2026-01-01&active=true");
        post302("/employees", csrf + "&code=QATECH2&firstName=QA"
                + "&lastName=Tech Two&hireDate=2026-01-01&active=true");
        e1 = id("SELECT employee_id FROM employees"
                + " WHERE employee_code='QATECH1'");
        e2 = id("SELECT employee_id FROM employees"
                + " WHERE employee_code='QATECH2'");

        // labor track + codes + prices
        post302("/labor/tracks", csrf + "&trackId=QT"
                + "&description=QA Track");
        post302("/labor/codes", csrf + "&code=QA-DIAG"
                + "&title=QA Diagnostic&defaultHours=1&taxable=on"
                + "&active=on&track=QT");
        post302("/labor/codes", csrf + "&code=QA-LUBE"
                + "&title=QA Lube&taxable=on&active=on");
        lc1 = id("SELECT labor_code_id FROM labor_codes"
                + " WHERE code='QA-DIAG'");
        lc2 = id("SELECT labor_code_id FROM labor_codes"
                + " WHERE code='QA-LUBE'");
        // price levels (labor + part prices reference them): the
        // onboarding flow's "Create missing price levels" setup
        String pricing = "/parts/price-update";
        post302(pricing + "/setup", "_csrf=" + csrf(get(pricing)));
        post302("/labor/prices", csrf + "&laborCodeId=" + lc1
                + "&levelCode=A&hourlyRate=120.00");
        post302("/labor/prices", csrf + "&laborCodeId=" + lc2
                + "&levelCode=A&hourlyRate=60.00");

        // part category + parts + prices
        post302("/parts/categories", csrf + "&code=QACAT&name=QA Parts");
        cat = id("SELECT category_id FROM part_categories"
                + " WHERE category_code='QACAT'");
        post302("/parts/new", csrf + "&partNumber=QA-PART-1"
                + "&description=QA Filter&categoryId=" + cat
                + "&stockItem=on&minimumQuantity=2&reorderQuantity=4");
        post302("/parts/new", csrf + "&partNumber=QA-PART-2"
                + "&description=QA Belt&stockItem=on"
                + "&minimumQuantity=1");
        post302("/parts/new", csrf + "&partNumber=QA-STALE-1"
                + "&description=QA Old Stock&stockItem=on"
                + "&minimumQuantity=1");
        p1 = id("SELECT part_id FROM parts"
                + " WHERE part_number='QA-PART-1'");
        p2 = id("SELECT part_id FROM parts"
                + " WHERE part_number='QA-PART-2'");
        p3 = id("SELECT part_id FROM parts"
                + " WHERE part_number='QA-STALE-1'");
        post302("/parts/" + p1 + "/prices", csrf
                + "&levelCode=A&unitPrice=25.00");
        post302("/parts/" + p2 + "/prices", csrf
                + "&levelCode=A&unitPrice=40.00");

        // vehicles (owner links feed reminders + vehicle reports)
        post302("/vehicles", csrf + "&vin=QA-VIN-1&customerId=" + c1
                + "&linkFrom=2026-01-01&make=QAmake&model=QAmodel"
                + "&year=2020&plate=QA-1&plateRegion=QA");
        post302("/vehicles", csrf + "&vin=QA-VIN-2&unitNumber=QA-UNIT-2"
                + "&customerId=" + c2 + "&linkFrom=2026-01-01");
        a1 = id("SELECT asset_id FROM assets WHERE vin='QA-VIN-1'");
        a2 = id("SELECT asset_id FROM assets WHERE vin='QA-VIN-2'");

        // appointments
        post302("/appointments", csrf + "&customerId=" + c1
                + "&employeeId=" + e1 + "&startsAt=" + todayS
                + " 09:00&minutes=60&notes=QA Appt One");
        post302("/appointments", csrf + "&customerId=" + c2
                + "&startsAt=" + tomorrowS + " 10:00&notes=QA Appt Two");

        // purchasing: PO-1 received (stock for WO-A), PO-2 open
        // (on-order)
        post302("/purchasing", csrf + "&vendorId=" + v2
                + "&poNumber=QA-PO-1&expectedAt=" + tomorrowS
                + "&notes=QA seed stock"
                + "&linePartNumber=QA-PART-1&lineDescription=QA Filter"
                + "&lineQuantity=10&lineUnitCost=8.00");
        long po1 = id("SELECT purchase_order_id FROM purchase_orders"
                + " WHERE purchase_order_number='QA-PO-1'");
        post302("/purchasing/" + po1 + "/receive", csrf
                + "&quantity=10");
        post302("/purchasing", csrf + "&vendorId=" + v1
                + "&poNumber=QA-PO-2&expectedAt=" + tomorrowS
                + "&notes=QA on order"
                + "&linePartNumber=QA-PART-2&lineDescription=QA Belt"
                + "&lineQuantity=5&lineUnitCost=12.00");

        // inventory adjustments: stock p3 (+) and a negative move
        // (inventory-nonro: quantity_change < 0, no WO part link)
        post302("/inventory/adjust", csrf + "&partId=" + p3
                + "&delta=5&reason=QA seed stock");
        post302("/inventory/adjust", csrf + "&partId=" + p3
                + "&delta=-1&reason=QA shrink");
        // QA-PART-2's PO stays open (inventory-onorder), so its WO
        // lines need stock from the adjustment path instead.
        post302("/inventory/adjust", csrf + "&partId=" + p2
                + "&delta=5&reason=QA seed stock");

        // canned job + lines (canned-usage; applied to WO-A below)
        post302("/canned", csrf + "&code=QACJ1&name=QA Canned Brake"
                + "&description=QA brake job&active=true");
        cj1 = id("SELECT canned_job_id FROM canned_jobs"
                + " WHERE code='QACJ1'");
        post302("/canned/" + cj1 + "/lines", csrf + "&kind=part"
                + "&partId=" + p1 + "&description=QA Filter"
                + "&quantity=2");
        post302("/canned/" + cj1 + "/lines", csrf + "&kind=labor"
                + "&laborCodeId=" + lc2 + "&description=QA Lube"
                + "&quantity=1");

        // WO-A: full lifecycle -> complete on AR (terms=13) -> closed
        post302("/workorders", csrf + "&customerId=" + c1
                + "&woNumber=QAWO1&complaint=QA Full Service"
                + "&assetId=" + a1);
        wa = id("SELECT work_order_id FROM work_orders"
                + " WHERE work_order_number='QAWO1'");
        post302("/workorders/" + wa + "/labor", csrf + "&laborCodeId="
                + lc1 + "&description=QA Diagnostic&hours=1.5"
                + "&rate=120.00&employeeId=" + e1
                + "&warranty=true&taxable=on");
        post302("/workorders/" + wa + "/parts", csrf + "&partId=" + p1
                + "&description=QA Filter&quantity=2&unitPrice=25.00"
                + "&unitCost=8.00&vendorId=" + v1 + "&taxable=on");
        post302("/workorders/" + wa + "/parts", csrf + "&partId=" + p2
                + "&description=QA Belt&quantity=1&unitPrice=40.00"
                + "&unitCost=12.00&taxable=false");
        post302("/workorders/" + wa + "/sublets", csrf + "&vendorId="
                + v2 + "&description=QA Sublet Machine"
                + "&salePrice=80.00&cost=50.00&taxable=on");
        post302("/workorders/" + wa + "/charges", csrf + "&kind=fee"
                + "&description=QA Shop Fee&amount=10.00&taxable=on");
        post302("/workorders/" + wa + "/punch", csrf + "&employeeId="
                + e1 + "&kind=in");
        post302("/workorders/" + wa + "/punch", csrf + "&employeeId="
                + e1 + "&kind=out");
        post302("/workorders/" + wa + "/canned", csrf + "&cannedJobId="
                + cj1);
        post302("/workorders/" + wa + "/complete", csrf
                + "&method=CASH&terms=13");
        inv = id("SELECT invoice_id FROM invoices"
                + " WHERE work_order_id=" + wa);
        // partial AR payment on receipt (aging balance stays > 0)
        post302("/accounting/ar/" + c1 + "/payment", csrf
                + "&amount=50.00&reference=QA-RCP-1&method=CHECK"
                + "&invoiceId=" + inv + "&allocAmount=50.00");
        pay = id("SELECT customer_payment_id FROM customer_payments"
                + " WHERE reference='QA-RCP-1'");
        post302("/workorders/" + wa + "/status", csrf
                + "&status=closed");

        // WO-B: open, unassigned labor (wo-all-open et al.)
        post302("/workorders", csrf + "&customerId=" + c2
                + "&woNumber=QAWO2&complaint=QA Open Job");
        wb = id("SELECT work_order_id FROM work_orders"
                + " WHERE work_order_number='QAWO2'");
        post302("/workorders/" + wb + "/labor", csrf
                + "&description=QA Open Diag&hours=0.5&rate=100.00"
                + "&taxable=on");
        post302("/workorders/" + wb + "/punch", csrf + "&employeeId="
                + e2 + "&kind=in");

        // estimate -> convert to WO-C -> estimate revision
        post302("/estimates", csrf + "&customerId=" + c1
                + "&problem=QA Estimate Job");
        ec = id("SELECT estimate_id FROM estimates"
                + " WHERE problem='QA Estimate Job'");
        post302("/estimates/" + ec + "/lines", csrf + "&kind=part"
                + "&partId=" + p2 + "&description=QA Belt"
                + "&quantity=1&unitPrice=40.00&taxable=on");
        post302("/estimates/" + ec + "/lines", csrf + "&kind=labor"
                + "&laborCodeId=" + lc2 + "&description=QA Lube"
                + "&quantity=1&unitPrice=60.00&taxable=on");
        post302("/estimates/" + ec + "/convert", csrf
                + "&woNumber=QAWO3");
        wc = id("SELECT work_order_id FROM work_orders"
                + " WHERE work_order_number='QAWO3'");
        post302("/workorders/" + wc + "/estimate-revisions", csrf
                + "&revisedAmount=120.00&approvedBy=QA Manager"
                + "&contactMethod=By Phone&phone=555-0301"
                + "&reason=QA revision");

        // WO-D: soft delete (wo-deleted)
        post302("/workorders", csrf + "&customerId=" + c1
                + "&woNumber=QAWO4&complaint=QA Doomed Job");
        wd = id("SELECT work_order_id FROM work_orders"
                + " WHERE work_order_number='QAWO4'");
        post302("/workorders/" + wd + "/delete", csrf
                + "&reason=QA duplicate");

        // maintenance reminder (vehicle-service-due)
        post302("/reminders/labor", csrf + "&laborCodeId=" + lc1
                + "&customerId=" + c1 + "&days=90&run=true");

        // banking: account, register transactions, drawer day, deposit
        post302("/accounting/banking/accounts", csrf
                + "&accountNumber=QA-ACCT-1&bankName=QA Bank"
                + "&accountType=Checking&abaNumber=021000021");
        ba1 = id("SELECT bank_account_id FROM bank_accounts"
                + " WHERE account_number='QA-ACCT-1'");
        post302("/accounting/banking/register/transactions", csrf
                + "&bankAccountId=" + ba1 + "&transType=Check"
                + "&checkDate=" + todayS + "&payee=QA Payee"
                + "&paymentAmount=75.50&memo=QA Check"
                + "&checkNumber=1001");
        post302("/accounting/banking/register/transactions", csrf
                + "&bankAccountId=" + ba1 + "&transType=Deposit"
                + "&checkDate=" + todayS + "&depositAmount=250.00"
                + "&memo=QA Deposit");
        post302("/accounting/banking/register/transactions", csrf
                + "&bankAccountId=" + ba1 + "&transType=Service Charge"
                + "&checkDate=" + todayS + "&paymentAmount=12.00"
                + "&memo=QA Service Charge");
        post302("/accounting/banking/register/transactions", csrf
                + "&bankAccountId=" + ba1 + "&transType=Returned Check"
                + "&checkDate=" + todayS + "&payee=QA NSF"
                + "&paymentAmount=30.00&memo=QA Returned");
        post302("/accounting/banking/drawer/day", csrf + "&cashDate="
                + todayS + "&beginningBalance=500.00");
        post302("/accounting/banking/deposit", csrf + "&bankAccountId="
                + ba1 + "&checkDate=" + todayS + "&payment=" + pay
                + "&memo=QA Deposit Link");

        // AP: bill + check payment (check-print, ap-payments)
        post302("/ap/bills", csrf + "&vendorId=" + v1
                + "&invoiceNumber=QA-BILL-1&billDate=" + todayS
                + "&dueDate=" + tomorrowS
                + "&linePartNumber=QA-PART-2&lineDescription=QA Belt"
                + "&lineQuantity=3&lineUnitCost=12.00");
        bill = id("SELECT vendor_bill_id FROM vendor_bills"
                + " WHERE vendor_invoice_number='QA-BILL-1'");
        post302("/ap/payments", csrf + "&vendorId=" + v1
                + "&amount=20.00&method=CHECK&reference=QA-CHK-1"
                + "&paidAt=" + todayS + "&apply=" + bill
                + "&amount_" + bill + "=20.00");

        // GL equity account + balanced adjustment: the seeded chart
        // has no equity rows, and gl-sources-of-funds reads posted
        // equity balances (WO completions post revenue/expense only).
        post302("/accounting/chart", csrf + "&code=3100"
                + "&name=QA Retained Earnings&type=equity&active=on");
        long eq = id("SELECT ledger_account_id FROM ledger_accounts"
                + " WHERE account_code='3100'");
        // Row-aligned arrays: debit[i]/credit[i] share index i, so
        // each row must carry both (empty on the unused side).
        long checking = id("SELECT ledger_account_id FROM ledger_accounts"
                + " WHERE account_code='1000'");
        post302("/accounting/adjustments", csrf + "&date=" + todayS
                + "&reason=QA seed equity&acct=" + checking
                + "&debit=100.00&debit=&acct=" + eq
                + "&credit=&credit=100.00"
                + "&desc=QA seed&desc=QA seed equity");

        // interchange exports (export_marks; the family itself reads
        // external_record_links — AutosImport-only, see ground truth).
        // QB export fails closed until the interfaces tab maps every
        // account slot the file needs (legacy tblMCIInterface parity).
        post302("/system/settings", csrf + "&tab=interfaces"
                + "&qbChecking=1000&qbAccountsReceivable=1100"
                + "&qbInventoryAssets=1200&qbLaborIncome=4000"
                + "&qbInventoryIncome=4100&qbSubletIncome=4200"
                + "&qbHazmatIncome=4300&qbShopIncome=4400"
                + "&qbOtherIncome=4900&qbLaborCosts=5000"
                + "&qbInventoryCosts=5100&qbSubletCosts=5200"
                + "&qbHazmatCosts=5300&qbTaxesPaid=5400");
        post302("/system/qb-export", csrf + "&begin=" + beginS
                + "&end=" + endS + "&chkIncPrev=on&chkUnAr=on");
        post302("/system/peach-export", csrf + "&begin=" + beginS
                + "&end=" + endS + "&chkIncPrev=on&chkUnAr=on");
    }

    // ------------------------------------------------------------------
    // rendering
    // ------------------------------------------------------------------

    private Map<String, String> filtersFor(String id) {
        return switch (id) {
            case "inventory-single-ro" ->
                    Map.of("part", String.valueOf(p1),
                            "wo", String.valueOf(wa));
            case "inventory-part-history" ->
                    Map.of("part", String.valueOf(p1));
            case "inventory-stale" ->
                    // fresh shop: every movement is today, so the
                    // default 365-day window is legitimately empty;
                    // a future cutoff exercises the SQL surface.
                    Map.of("staleDays", "-30");
            default -> Map.of();
        };
    }

    private String query(Map<String, String> filters) {
        if (filters.isEmpty()) {
            return "";
        }
        StringBuilder q = new StringBuilder("?");
        boolean first = true;
        for (var e : filters.entrySet()) {
            if (!first) {
                q.append('&');
            }
            first = false;
            q.append(enc(e.getKey())).append('=')
                    .append(enc(e.getValue()));
        }
        return q.toString();
    }

    private int renderApi(String id, Map<String, String> filters)
            throws Exception {
        var response = getResp("/api/v1/reports/" + id
                + query(filters));
        assertEquals(200, response.statusCode(),
                id + " -> " + response.statusCode() + " "
                        + response.body());
        JsonNode tree = json.readTree(response.body());
        assertTrue(tree.has("totalCount"), id + " shape: "
                + response.body());
        return tree.get("totalCount").asInt();
    }

    private void renderPage(String id, Map<String, String> filters)
            throws Exception {
        var response = getResp("/reports/view/" + id + query(filters));
        assertEquals(200, response.statusCode(),
                id + " -> " + response.statusCode());
        assertFalse(response.body().contains("Internal error. Reference"),
                id + " rendered the error page");
        pageOk.add(id);
    }

    /** Ground-truth the legitimate zero-row families (QA-5 rule: a
     *  zero is verified against SQL predicates before it is called
     *  anything). */
    private void groundTruthZero(String label) throws Exception {
        switch (label) {
            case "interface-exports" -> assertEquals(0,
                    count("SELECT COUNT(*) FROM external_record_links"),
                    "external_record_links is written only by"
                            + " AutosImport — no app POST path feeds it");
            case "core-usage" -> assertEquals(0,
                    count("SELECT COUNT(*) FROM work_order_parts"
                            + " WHERE core_charge > 0"),
                    "all four addPart call sites pass null/zero core"
                            + " charge — no POST path can seed it");
            case "inventory-stale-default" -> assertEquals(0,
                    count("SELECT COUNT(*) FROM inventory_movements"
                            + " WHERE occurred_at < CURDATE()"),
                    "every movement is today; nothing idle 365 days");
            default -> fail("unexpected zero-row family: " + label);
        }
    }

    @Test
    void everyFamilyRendersOnApiAndPageWithSeededData() throws Exception {
        try (var context = launch()) {
            String csrf = setup();
            seed(csrf);

            JsonNode families = json.readTree(get("/api/v1/reports"))
                    .get("families");
            assertNotNull(families, "registry index shape");
            assertEquals(111, families.size(), "registry count");
            Set<String> ids = new TreeSet<>();
            for (JsonNode f : families) {
                String id = f.get("reportId").asText();
                assertTrue(ids.add(id), "duplicate family: " + id);
            }
            assertEquals(111, ids.size());

            for (String id : ids) {
                Map<String, String> filters = filtersFor(id);
                apiRows.put(id, renderApi(id, filters));
                renderPage(id, filters);
            }
            // default-window stale render (expected legitimate empty)
            defaultStaleRows = renderApi("inventory-stale", Map.of());
            renderPage("inventory-stale", Map.of());

            List<String> zeros = new ArrayList<>();
            for (var e : apiRows.entrySet()) {
                if (e.getValue() == 0) {
                    zeros.add(e.getKey());
                }
            }
            System.out.println("zero-row families: " + zeros);
            for (String label : zeros) {
                groundTruthZero(label);
            }
            groundTruthZero("inventory-stale-default");
            assertEquals(0, defaultStaleRows);

            assertEquals(111, pageOk.size(),
                    "every family rendered as a page too");

            // positive ground-truth spot checks on the seed itself
            assertEquals(3, count("SELECT COUNT(*) FROM customers"));
            assertTrue(count("SELECT COUNT(*) FROM work_orders") >= 4);
            assertTrue(count("SELECT COUNT(*) FROM invoices") >= 1);
            assertTrue(count("SELECT COUNT(*) FROM journal_entries")
                    >= 1);
            assertTrue(count("SELECT COUNT(*) FROM time_entries") >= 2);
            assertTrue(count("SELECT COUNT(*) FROM maintenance_reminders"
                    + " WHERE status='active'") >= 1);

            StringBuilder table = new StringBuilder(
                    "fx-portable-reports-populated render table\n"
                    + "family\tapiRows\tpageOk\n");
            for (String id : ids) {
                table.append(id).append('\t').append(apiRows.get(id))
                        .append('\t').append(pageOk.contains(id))
                        .append('\n');
            }
            table.append("inventory-stale(default)\t")
                    .append(defaultStaleRows).append("\n");
            System.out.println(table);
        }
    }
}
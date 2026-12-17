package net.errs.portable;

import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** QA lane fx-probe-bill-detail: the AP bill lifecycle (vendor bills,
 *  bill entry, payment application, payment history) on the DEFAULT
 *  portable profile (in-memory H2, --experiment launch — the
 *  PortableVehiclesTest harness pattern). Proves the write ladder and
 *  the payment contract on H2, where F8-class divergences (MySQL-only
 *  error codes, raw binds) would surface as 500s instead of clean 4xx:
 *  the allocation ceiling, the exact-sum contract, the reference
 *  idempotency 409, the intra-list duplicate bill 400, the F4 width
 *  caps, the F9 date/number parses, and the JSON-only API family.
 *  SQL ground truth is read back from the same H2 DataSource. */
class PortableApBillLifecycleTest {
    @TempDir Path dir;
    private final String token = UUID.randomUUID().toString();
    private URI base;
    private HttpClient browser;
    private DataSource dataSource;

    private ServletWebServerApplicationContext launch() {
        var app = new SpringApplication(ErrsApplication.class);
        var context = (ServletWebServerApplicationContext) app.run(
                "--spring.profiles.active=portable",
                "--server.address=127.0.0.1", "--server.port=0",
                "--errs.open-browser=false", "--errs.setup-token=" + token,
                "--bookshelf.path=" + dir.resolve("books"),
                "--bookshelf.preview-cache.path=" + dir.resolve("cache"),
                "--experiment");
        base = URI.create("http://127.0.0.1:"
                + context.getWebServer().getPort());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .build();
        dataSource = context.getBean(DataSource.class);
        return context;
    }

    private HttpResponse<String> send(String path, String type, byte[] body)
            throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null)
            request.header("Content-Type", type)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return browser.send(request.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(path, null, null);
    }

    private String get200(String path) throws Exception {
        var response = get(path);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private String csrf(String html) {
        var match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private HttpResponse<String> post(String path, String fields)
            throws Exception {
        return send(path, "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> postJson(String path, String json)
            throws Exception {
        // CSRF is enforced on the portable profile; the token travels
        // in the header (JSON bodies cannot carry form parameters).
        var request = HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", csrf(get200("/")))
                .POST(HttpRequest.BodyPublishers.ofByteArray(
                        json.getBytes(StandardCharsets.UTF_8)));
        return browser.send(request.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void setupAndSkip() throws Exception {
        String fields = "_csrf=" + csrf(get200("/setup"))
                + "&username=test&shopName=FXPortableAp"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        assertEquals(302,
                post("/setup/import/skip", "_csrf=" + csrf(prompt))
                        .statusCode());
    }

    /** One H2 scalar from the app's own DataSource (SQL ground truth). */
    private Object sql(String query) throws Exception {
        try (var c = dataSource.getConnection();
                var s = c.createStatement();
                var r = s.executeQuery(query)) {
            assertTrue(r.next(), "no row: " + query);
            return r.getObject(1);
        }
    }

    private static String num(Object v) {
        return v == null ? "null" : new BigDecimal(v.toString())
                .stripTrailingZeros().toPlainString();
    }

    private static String group(String body, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":(\\d+)")
                .matcher(body);
        assertTrue(m.find(), "missing " + key + " in " + body);
        return m.group(1);
    }

    @Test
    void apBillLifecycleOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();

            // ---- reads on a fresh shop (empty grids, H2 SQL) ----
            assertTrue(get200("/ap").contains("No bills match."),
                    "empty AP grid renders the empty state");
            assertTrue(get200("/ap/payments").contains("data-live-list"),
                    "payments grid renders");
            assertTrue(get200("/ap/sublets").contains("data-live-list"),
                    "sublets grid renders");
            assertEquals(200, get("/api/v1/ap/bills").statusCode());
            assertTrue(get200("/api/v1/ap/bills?q=zzznomatch")
                    .contains("\"total\":0"), "API negative control");

            // ---- vendor fixture through the app ----
            var vendor = post("/vendors", "_csrf=" + csrf(get200("/"))
                    + "&vendorCode=FXPAPB-V&name=FXPAPB Vendor"
                    + "&active=on");
            assertEquals(302, vendor.statusCode());
            String vendorId = vendor.headers().firstValue("location")
                    .orElseThrow().replaceAll(".*/vendors/", "");
            assertTrue(vendorId.matches("\\d+"), "vendor redirect");

            // ---- bill entry (page form) -> posted + journal ----
            var bill1 = post("/ap/bills", "_csrf=" + csrf(get200("/"))
                    + "&vendorId=" + vendorId
                    + "&invoiceNumber=FXPAPB-INV1&billDate=2026-12-17"
                    + "&lineDescription=widgets&lineQuantity=2"
                    + "&lineUnitCost=25.00");
            assertEquals(302, bill1.statusCode());
            String billId = bill1.headers().firstValue("location")
                    .orElseThrow().replaceAll(".*/ap/bills/", "");
            assertTrue(billId.matches("\\d+"), "bill redirect");

            String detail = get200("/ap/bills/" + billId);
            assertTrue(detail.contains("FXPAPB-INV1"),
                    "detail heading carries the invoice");
            assertTrue(detail.contains("50.00"), "detail shows total");

            // SQL ground truth: row, status, total, balanced journal
            assertEquals("posted", sql("SELECT status FROM vendor_bills"
                    + " WHERE vendor_bill_id=" + billId));
            assertEquals("50", num(sql("SELECT total_amount FROM vendor_bills"
                    + " WHERE vendor_bill_id=" + billId)));
            assertEquals("2", num(sql("SELECT quantity FROM vendor_bill_lines"
                    + " WHERE vendor_bill_id=" + billId)));
            assertEquals("1", num(sql("SELECT COUNT(*) FROM (SELECT"
                    + " je.journal_entry_id FROM journal_entries je"
                    + " JOIN journal_lines jl ON jl.journal_entry_id="
                    + " je.journal_entry_id WHERE je.source_kind="
                    + "'vendor_bill' AND je.source_reference='BILL-"
                    + billId + "' GROUP BY je.journal_entry_id"
                    + " HAVING SUM(jl.debit)=SUM(jl.credit)) t")));
            // apExpense slot default 5000 Dr / AP 1060 Cr
            assertEquals("1", num(sql("SELECT COUNT(*) FROM journal_lines jl"
                    + " JOIN journal_entries je ON je.journal_entry_id="
                    + " jl.journal_entry_id JOIN ledger_accounts la ON"
                    + " la.ledger_account_id=jl.ledger_account_id"
                    + " WHERE je.source_reference='BILL-" + billId
                    + "' AND la.account_code='5000' AND jl.debit>0")));
            assertEquals("1", num(sql("SELECT COUNT(*) FROM journal_lines jl"
                    + " JOIN journal_entries je ON je.journal_entry_id="
                    + " jl.journal_entry_id JOIN ledger_accounts la ON"
                    + " la.ledger_account_id=jl.ledger_account_id"
                    + " WHERE je.source_reference='BILL-" + billId
                    + "' AND la.account_code='1060' AND jl.credit>0")));

            // ---- F4 width caps on H2 (100 in, 101 rejected) ----
            assertEquals(302, post("/ap/bills", "_csrf="
                    + csrf(get200("/")) + "&vendorId=" + vendorId
                    + "&invoiceNumber=" + "i".repeat(100)
                    + "&billDate=2026-12-17&lineDescription=x"
                    + "&lineQuantity=1&lineUnitCost=1.00").statusCode());
            assertEquals(400, post("/ap/bills", "_csrf="
                    + csrf(get200("/")) + "&vendorId=" + vendorId
                    + "&invoiceNumber=" + "i".repeat(101)
                    + "&billDate=2026-12-17&lineDescription=x"
                    + "&lineQuantity=1&lineUnitCost=1.00").statusCode());

            // ---- F9 parses on H2 ----
            assertEquals(400, post("/ap/bills", "_csrf="
                    + csrf(get200("/")) + "&vendorId=" + vendorId
                    + "&billDate=garbage&lineDescription=x"
                    + "&lineQuantity=1&lineUnitCost=1.00").statusCode());
            assertEquals(400, post("/ap/bills", "_csrf="
                    + csrf(get200("/")) + "&vendorId=999999999"
                    + "&billDate=2026-12-17&lineDescription=x"
                    + "&lineQuantity=1&lineUnitCost=1.00").statusCode());

            // ---- API bill creation (JSON) ----
            var apiBill = postJson("/api/v1/ap/bills",
                    "{\"vendorId\":" + vendorId
                    + ",\"invoiceNumber\":\"FXPAPB-INV2\""
                    + ",\"billDate\":\"2026-12-17\",\"dueDate\":\"2027-01-16\""
                    + ",\"lines\":[{\"description\":\"service\","
                    + "\"quantity\":3,\"unitCost\":10.00}]}");
            assertEquals(201, apiBill.statusCode(), apiBill.body());
            String bill2 = group(apiBill.body(), "vendorBillId");
            assertEquals("30", num(sql("SELECT total_amount"
                    + " FROM vendor_bills WHERE vendor_bill_id=" + bill2)));
            String apiDetail = get200("/api/v1/ap/bills/" + bill2);
            assertTrue(apiDetail.contains("\"lines\""), "API detail lines");
            assertTrue(apiDetail.contains("service"), "API detail line text");

            // ---- API JSON-only contract ----
            // Form-encoded POST: CSRF travels in the header (the token
            // is checked before content negotiation), so the handler
            // still answers 415 for the non-JSON body.
            var formPost = HttpRequest
                    .newBuilder(base.resolve("/api/v1/ap/bills"))
                    .header("Content-Type",
                            "application/x-www-form-urlencoded")
                    .header("X-CSRF-TOKEN", csrf(get200("/")))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(
                            "vendorId=1".getBytes(StandardCharsets.UTF_8)));
            assertEquals(415, browser.send(formPost.build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(400, postJson("/api/v1/ap/bills", "{broken")
                    .statusCode(), "malformed JSON is 400, not 500");

            // ---- payment contract: ceilings + exact sum (page form) --
            String pay = "_csrf=" + csrf(get200("/"));
            // zero allocations
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-Z&method=CHECK"
                    + "&paidAt=2026-12-17").statusCode());
            // over-allocation (bill1 total 50, allocate 60: exact sum
            // but above the bill ceiling)
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-O&method=CHECK"
                    + "&paidAt=2026-12-17&apply=" + billId
                    + "&amount=60.00&amount_" + billId + "=60.00")
                    .statusCode());
            // under-allocation (amount 50, allocate 10)
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-U&method=CHECK"
                    + "&paidAt=2026-12-17&apply=" + billId
                    + "&amount=50.00&amount_" + billId + "=10.00")
                    .statusCode());
            // unknown bill
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-X&method=CHECK"
                    + "&paidAt=2026-12-17&apply=999999999"
                    + "&amount=1.00&amount_999999999=1.00").statusCode());
            // missing reference / method / date
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&method=CHECK&paidAt=2026-12-17"
                    + "&apply=" + billId + "&amount_" + billId + "=1.00")
                    .statusCode());
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-M&paidAt=2026-12-17"
                    + "&apply=" + billId + "&amount_" + billId + "=1.00")
                    .statusCode());
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-D&method=CHECK"
                    + "&paidAt=garbage&apply=" + billId
                    + "&amount_" + billId + "=1.00").statusCode());

            // ---- intra-list duplicate bill: 400 on BOTH profiles ----
            // (MySQL hits 1062 -> Validation; H2 reports 23505 — the
            // engine's 1062-only catch would surface an Invariant 500,
            // so the module must reject the duplicate up front.)
            assertEquals(400, postJson("/api/v1/ap/payments",
                    "{\"vendorId\":" + vendorId
                    + ",\"method\":\"CHECK\",\"paidAt\":\"2026-12-17\""
                    + ",\"reference\":\"FXPAPB-2X\",\"amount\":30"
                    + ",\"allocations\":[{\"vendorBillId\":" + bill2
                    + ",\"amount\":15},{\"vendorBillId\":" + bill2
                    + ",\"amount\":15}]}").statusCode(),
                    "same bill twice in one payment is a 400, not a 500");

            // ---- valid payment (page form): blank amount = sum ----
            var paid = post("/ap/payments", pay + "&vendorId=" + vendorId
                    + "&reference=FXPAPB-P1&method=CHECK"
                    + "&paidAt=2026-12-17&apply=" + billId
                    + "&amount_" + billId + "=50.00");
            assertEquals(302, paid.statusCode(), paid.body());
            // replay -> 409 (idempotency key)
            assertEquals(409, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-P1&method=CHECK"
                    + "&paidAt=2026-12-17&apply=" + billId
                    + "&amount_" + billId + "=50.00").statusCode());
            // bill fully paid: status + allocation rendering
            assertEquals("paid", sql("SELECT status FROM vendor_bills"
                    + " WHERE vendor_bill_id=" + billId));
            detail = get200("/ap/bills/" + billId);
            assertTrue(detail.contains("FXPAPB-P1"),
                    "detail shows the payment reference");
            assertTrue(detail.contains("CHECK"),
                    "detail shows the payment method");
            // over-pay a fully-paid bill -> ceiling 400
            assertEquals(400, post("/ap/payments", pay + "&vendorId="
                    + vendorId + "&reference=FXPAPB-C&method=CHECK"
                    + "&paidAt=2026-12-17&apply=" + billId
                    + "&amount_" + billId + "=0.01").statusCode());
            // payment history finds the reference
            assertTrue(get200("/ap/payments?q=FXPAPB-P1")
                    .contains("FXPAPB-P1"), "history finds the payment");

            // ---- API payment (JSON): 201 + replay 409 ----
            var apiPay = postJson("/api/v1/ap/payments",
                    "{\"vendorId\":" + vendorId + ",\"method\":\"CHECK\""
                    + ",\"paidAt\":\"2026-12-17\",\"reference\":\"FXPAPB-P2\""
                    + ",\"allocations\":[{\"vendorBillId\":" + bill2
                    + ",\"amount\":30}]}");
            assertEquals(201, apiPay.statusCode(), apiPay.body());
            assertEquals(409, postJson("/api/v1/ap/payments",
                    "{\"vendorId\":" + vendorId + ",\"method\":\"CHECK\""
                    + ",\"paidAt\":\"2026-12-17\",\"reference\":\"FXPAPB-P2\""
                    + ",\"allocations\":[{\"vendorBillId\":" + bill2
                    + ",\"amount\":30}]}").statusCode(),
                    "reference replay is 409 on H2 too");

            // ---- open-bills reflects the remaining balance; the F4
            // width-probe bill (1.00) is the only open one ----
            String open = get200("/api/v1/ap/vendors/" + vendorId
                    + "/open-bills");
            assertTrue(open.contains("\"balance\":1.00"),
                    "open bill carries its remaining balance: " + open);
            assertTrue(open.contains("iiii"),
                    "open bill is the 100-char invoice fixture: " + open);
            assertEquals("1", num(sql("SELECT "
                    + "((SELECT COALESCE(SUM(b.total_amount),0)"
                    + " FROM vendor_bills b WHERE b.vendor_id=" + vendorId
                    + " AND b.shop_id=1 AND b.status IN"
                    + " ('posted','paid'))"
                    + " -(SELECT COALESCE(SUM(p.amount),0)"
                    + " FROM vendor_payments p WHERE p.vendor_id=" + vendorId
                    + " AND p.shop_id=1))")) ,
                    "vendor balance nets bills minus payments");
            // API status partition parity with SQL
            assertTrue(get200("/api/v1/ap/bills?status=open")
                    .contains("\"total\":1"),
                    "open partition holds the F4 bill");
            assertTrue(get200("/api/v1/ap/bills?status=paid")
                    .contains("\"total\":2"),
                    "paid partition holds both paid bills");
        }
    }
}

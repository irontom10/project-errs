package net.errs.portable;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.regex.Pattern;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

class EngineOnboardingTest {
    @TempDir Path dir;
    private final String token = UUID.randomUUID().toString();
    private URI base;
    private HttpClient browser;

    private ServletWebServerApplicationContext launch(String storage) {
        var app = new SpringApplication(ErrsApplication.class);
        var context = (ServletWebServerApplicationContext) app.run(
                "--spring.profiles.active=portable", "--server.address=127.0.0.1", "--server.port=0",
                "--errs.open-browser=false", "--errs.setup-token=" + token,
                "--bookshelf.path=" + dir.resolve("books"), "--bookshelf.preview-cache.path=" + dir.resolve("cache"),
                storage);
        base = URI.create("http://127.0.0.1:" + context.getWebServer().getPort());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        return context;
    }

    private HttpResponse<String> send(String path, String type, byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null)
            request.header("Content-Type", type).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String get(String path) throws Exception {
        var response = send(path, null, null);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private String csrf(String html) {
        var match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private HttpResponse<String> post(String path, String fields) throws Exception {
        return send(path,"application/x-www-form-urlencoded",fields.getBytes(StandardCharsets.UTF_8));
    }

    private String setup() throws Exception {
        String fields = "_csrf=" + csrf(get("/setup")) + "&username=test&shopName=TestShop"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(403,post("/setup",fields+"wrong").statusCode());
        var result = post("/setup",fields+token);
        assertEquals(302,result.statusCode());
        assertTrue(result.headers().firstValue("location").orElseThrow().endsWith("/setup/import"));
        String prompt = get("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        return csrf(prompt);
    }

    private HttpResponse<String> upload(String csrf, byte[] snapshot) throws Exception {
        String boundary = "errs-" + UUID.randomUUID();
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"_csrf\"\r\n\r\n"+csrf
                +"\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"database\"; filename=\"test.mdb\""
                +"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        bytes.write(snapshot);
        bytes.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        return send("/setup/import","multipart/form-data; boundary="+boundary,bytes.toByteArray());
    }

    @Test void ownerCanRetryAndImportOnce() throws Exception {
        var fixture = new EnginePortableTest();
        fixture.dir = dir;
        fixture.fixture();
        try (var context=launch("--errs.data-dir="+fixture.shop); var client=browser) {
            // Prefill is experiment-only; a saved shop must not expose it.
            assertFalse(get("/setup").contains("password123"));
            String csrf=setup();
            assertTrue(upload(csrf,new byte[]{0,1,2}).body().contains("Import failed"));
            assertEquals(302,upload(csrf, Files.readAllBytes(fixture.source)).statusCode());
            assertTrue(get("/").contains("TestShop"));
            assertTrue(get("/workorders/17950").contains("128.04"));
            assertEquals(403,send("/setup/import",null,null).statusCode());
        }
        fixture.save();
        assertEquals(-1,Files.mismatch(fixture.source,fixture.output));
    }

    @Test void experimentStartsFreshAfterSkip() throws Exception {
        try (var context=launch("--experiment"); var client=browser) {
            String csrf=setup();
            assertEquals(302,post("/setup/import/skip","_csrf="+csrf).statusCode());
            assertEquals(403,send("/setup/import",null,null).statusCode());
            assertTrue(get("/").contains("Experiment mode"));
            checkPopulatedListsAndPricing();
            assertTrue(get("/workorders/closed").contains("No work orders."));
            assertTrue(get("/workorders/closed?from=2026-12-12&to=2026-12-12&paid=unpaid")
                    .contains("No work orders."));
            checkReclose();
            checkNumbering();
        }
        try (var context=launch("--experiment"); var client=browser) {
            String html=get("/setup");
            assertTrue(html.contains("First-time setup"));
            assertTrue(html.contains("value=\"admin\""));
            assertTrue(html.contains("value=\"password123\""));
            assertTrue(html.contains("value=\"" + token + "\""));
        }
    }

    @Test
    void freshInstallWithoutConfiguredTokenAllowsSetup() throws Exception {
        // QA-5/F6: portable is the DEFAULT profile and ships no setup
        // token anywhere — no default, no docs, no launch script. The
        // fail-closed check bricked every fresh install: the setup form
        // demanded a token no installer could ever know and every POST
        // returned 403. The token is an operator lock — set -> enforced
        // (setup() above covers that); unset -> setup must work.
        try (var context = (ServletWebServerApplicationContext)
                new SpringApplication(ErrsApplication.class).run(
                "--spring.profiles.active=portable", "--server.address=127.0.0.1",
                "--server.port=0", "--errs.open-browser=false",
                "--bookshelf.path=" + dir.resolve("books2"),
                "--bookshelf.preview-cache.path=" + dir.resolve("cache2"),
                "--errs.data-dir=" + dir.resolve("shop-no-token"))) {
            base = URI.create("http://127.0.0.1:"
                    + context.getWebServer().getPort());
            browser = HttpClient.newBuilder()
                    .cookieHandler(new CookieManager()).build();
            String fields = "_csrf=" + csrf(get("/setup"))
                    + "&username=test&shopName=NoTokenShop"
                    + "&password=temporary123&confirm=temporary123&setupToken=";
            var result = post("/setup", fields);
            assertEquals(302, result.statusCode(),
                    "a fresh install with no configured token must be able "
                    + "to complete setup");
            assertTrue(result.headers().firstValue("location").orElseThrow()
                    .endsWith("/setup/import"));
            // The session is authenticated: the import prompt renders.
            assertTrue(get("/setup/import").contains("Would you like to import"));
        }
    }

    private void checkPopulatedListsAndPricing() throws Exception {
        assertEquals(302,post("/customers","_csrf="+csrf(get("/"))
                +"&customerKind=business&companyName=FleetTest").statusCode());
        assertTrue(get("/customers").contains("FleetTest"));
        var estimate=post("/estimates","_csrf="+csrf(get("/"))
                +"&customerId=1&estimateNumber=201&problem=NoExpiry");
        assertEquals(302,estimate.statusCode());
        assertTrue(get(java.net.URI.create(estimate.headers().firstValue("location").orElseThrow())
                .getPath()).contains("NoExpiry"));
        assertEquals(302,post("/parts/new","_csrf="+csrf(get("/"))
                +"&partNumber=LowTest&description=Sample&stockItem=on&minimumQuantity=2").statusCode());
        assertTrue(get("/inventory/low").contains("LowTest"));
        assertTrue(get("/reports/view/customer-list?size=10").contains(">10</option>"));
        var csv = send("/api/v1/reports/customer-list/csv", null, null);
        assertEquals(200, csv.statusCode());
        assertEquals("attachment; filename=\"customer-list.csv\"",
                csv.headers().firstValue("Content-Disposition").orElseThrow());
        assertTrue(csv.body().contains("FleetTest"));
        String pricing = "/parts/price-update";
        String prompt = get(pricing);
        assertTrue(prompt.contains("Create missing price levels"));
        assertEquals(302,post(pricing+"/setup","_csrf="+csrf(prompt)).statusCode());
        assertTrue(get(pricing).contains("Run Update"));
        assertEquals(302,post("/parts/1/prices","_csrf="+csrf(get("/"))
                +"&levelCode=A&unitPrice=10.00").statusCode());
        assertEquals(302,post(pricing+"/setup","_csrf="+csrf(get("/"))).statusCode());
        assertTrue(get(pricing).contains("10.00"));
        assertEquals(302,post(pricing,"_csrf="+csrf(get(pricing))
                +"&partIds=1&percentA=5&percentB=0&percentC=0&percentD=0").statusCode());
        assertTrue(get(pricing).contains("10.50"));
        String history = "/reports/view/inventory-single-ro";
        assertTrue(get(history).contains("Enter both a part and a work order"));
        assertTrue(get(history+"?part=LowTest").contains("value=\"LowTest\""));
        assertTrue(get(history+"?part=LowTest&wo=1").contains("No records."));
    }

    private void checkReclose() throws Exception {
        assertEquals(302,post("/customers","_csrf="+csrf(get("/"))
                +"&customerKind=business&companyName=ExemptFleet&taxExempt=true").statusCode());
        String wizard = get("/workorders/new?customerId=2&company=FleetTest");
        assertTrue(wizard.contains("#2 ExemptFleet"));
        // Round 7 item 3: the tax-exempt select is off the new-WO
        // form; an absent taxExempt inherits the customer's exempt
        // status server-side (create() fallback).
        assertFalse(wizard.contains("name=\"taxExempt\""));
        assertEquals(302,post("/workorders","_csrf="+csrf(wizard)
                +"&customerId=2&woNumber=101&complaint=Test").statusCode());
        String wo = "/workorders/1";
        assertEquals(302,post(wo+"/labor","_csrf="+csrf(get(wo))
                +"&description=Diagnostic&hours=1.25&rate=165").statusCode());
        String first = get(wo);
        // Inherited exempt: the only value="false" selected candidate
        // on the page is the taxExempt select (taxParts/taxLabor
        // default yes), so its absence proves the inheritance landed.
        assertFalse(first.contains("value=\"false\" selected"));
        assertTrue(first.contains("action=\"/workorders/1/complete\""));
        assertEquals(302,post(wo+"/complete","_csrf="+csrf(first)+"&method=CASH").statusCode());
        assertEquals(302,post(wo+"/reopen","_csrf="+csrf(get(wo))+"&reason=Correction").statusCode());
        String reopened = get(wo);
        assertFalse(reopened.contains("action=\"/workorders/1/complete\""));
        assertTrue(reopened.contains("action=\"/workorders/1/reclose\""));
        assertEquals(302,post(wo+"/reclose","_csrf="+csrf(reopened)+"&method=CASH").statusCode());
        assertTrue(get(wo+"/invoice").contains("101-C2"));
    }

    private void checkNumbering() throws Exception {
        String counter = "/workorders/new?customerId=1&ticket=counter";
        assertTrue(get(counter).contains("value=\"OC1\""));
        assertEquals(302,post("/workorders","_csrf="+csrf(get(counter))
                +"&customerId=1&ticket=counter&woNumber=OC9").statusCode());
        assertTrue(get(counter).contains("value=\"OC10\""));
        assertTrue(get("/workorders/new?customerId=1").contains("value=\"102\""));

        String quick = get("/estimates/new?q=FleetTest&customerId=1");
        assertTrue(quick.contains("#1 FleetTest"));
        assertTrue(quick.contains("customerId=1&amp;q=FleetTest"));
        var created = post("/estimates","_csrf="+csrf(quick)+"&customerId=1&problem=Replacement");
        assertEquals(302,created.statusCode());
        assertTrue(get(URI.create(created.headers().firstValue("location").orElseThrow())
                .getPath()).contains("Estimate 202"));
    }
}

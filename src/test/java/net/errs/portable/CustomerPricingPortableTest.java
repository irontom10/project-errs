package net.errs.portable;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Pattern;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** QA lane fx-probe-customer-pricing: the customer pricing cluster
 *  (customer_pricing / customer_contract_prices / pricing_matrix_tiers)
 *  on the DEFAULT portable profile (in-memory H2, --experiment launch,
 *  app-POST seeding — the EngineOnboardingTest helper pattern). Proves
 *  the whole write/read ladder on H2, including the ON DUPLICATE KEY
 *  upserts, the migration-013 installed section and the quote
 *  resolution ladder; the dev-profile twin is CustomerPricingPageTest
 *  and the live 139-check battery is in FX-CUSTOMER-PRICING.md. */
class CustomerPricingPortableTest {

    @TempDir
    Path dir;
    private final String token = UUID.randomUUID().toString();
    private URI base;
    private HttpClient browser;

    private ServletWebServerApplicationContext launch() {
        var app = new SpringApplication(ErrsApplication.class);
        var context = (ServletWebServerApplicationContext) app.run(
                "--spring.profiles.active=portable", "--server.address=127.0.0.1",
                "--server.port=0", "--errs.open-browser=false",
                "--errs.setup-token=" + token,
                "--bookshelf.path=" + dir.resolve("books"),
                "--bookshelf.preview-cache.path=" + dir.resolve("cache"),
                "--experiment");
        base = URI.create("http://127.0.0.1:" + context.getWebServer().getPort());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        return context;
    }

    private HttpResponse<String> send(String path, String type, byte[] body)
            throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null)
            request.header("Content-Type", type).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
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
        var match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private HttpResponse<String> post(String path, String fields) throws Exception {
        return send(path, "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8));
    }

    private void setupAndSkip() throws Exception {
        String fields = "_csrf=" + csrf(get200("/setup"))
                + "&username=test&shopName=FXPortable"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        assertEquals(302, post("/setup/import/skip", "_csrf=" + csrf(prompt)).statusCode());
    }

    @Test
    void customerPricingClusterOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();
            // Fixtures through the app surfaces (fresh in-memory shop:
            // the first customer is id 1).
            assertEquals(302, post("/customers", "_csrf=" + csrf(get200("/"))
                    + "&customerKind=business&companyName=FXPortablePricing").statusCode());
            assertEquals(302, post("/parts/new", "_csrf=" + csrf(get200("/"))
                    + "&partNumber=FXPP1&description=Probe&stockItem=on"
                    + "&minimumQuantity=2").statusCode());

            // Baseline: installed section (migration 013 applied on H2),
            // default A/A profile, empty contracts state.
            String page = get200("/customers/1/pricing");
            assertTrue(page.contains("FXPortablePricing"), "customer id 1 is the fixture");
            assertTrue(page.contains("Custom parts matrix"),
                    "installed section must render (migration 013 on H2)");
            assertFalse(page.contains("Apply pricing migration 013 first"));
            assertTrue(page.contains("No contract prices."));
            assertTrue(page.contains("value=\"A\" selected=\"selected\""));

            // Profile save + round-trip + upsert (ON DUPLICATE KEY UPDATE
            // on H2) + edge classes.
            assertEquals(302, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=B&partsLevel=C&negotiatedRate=150").statusCode());
            page = get200("/customers/1/pricing");
            assertTrue(page.contains("value=\"B\" selected=\"selected\""));
            assertTrue(page.contains("value=\"C\" selected=\"selected\""));
            assertTrue(page.contains("value=\"150.0000\""));
            assertEquals(302, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=B&partsLevel=D&negotiatedRate=99").statusCode());
            page = get200("/customers/1/pricing");
            assertTrue(page.contains("value=\"D\" selected=\"selected\""));
            assertTrue(page.contains("value=\"99.0000\""));
            assertEquals(400, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=Z&partsLevel=D").statusCode());
            assertEquals(400, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=B&partsLevel=D&negotiatedRate=abc").statusCode());
            assertEquals(400, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=B&partsLevel=D&negotiatedRate=-5").statusCode());
            assertEquals(400, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=B&partsLevel=D&negotiatedRate=0.123456").statusCode());
            assertEquals(404, get("/customers/999999999/pricing").statusCode());
            assertEquals(400, get("/customers/abc/pricing").statusCode());

            // Customer matrix round-trip + edges (profile partsLevel is D).
            assertEquals(302, post("/customers/1/pricing/matrix",
                    "_csrf=" + csrf(get200("/")) + "&level=D&matrix=0%2C50%0A100%2C25")
                    .statusCode());
            page = get200("/customers/1/pricing");
            assertTrue(page.contains("0, 50"), "tier text round-trips on H2");
            assertTrue(page.contains("100, 25"));
            assertEquals(400, post("/customers/1/pricing/matrix",
                    "_csrf=" + csrf(get200("/")) + "&level=D&matrix=5%2C10").statusCode());
            assertEquals(302, post("/customers/1/pricing/matrix",
                    "_csrf=" + csrf(get200("/")) + "&level=D&matrix=").statusCode());

            // Contract prices: save, grid cells, upsert, edges, removal.
            assertEquals(302, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPP1&unitPrice=12.34")
                    .statusCode());
            page = get200("/customers/1/pricing");
            assertTrue(page.contains(">FXPP1</td>"));
            assertTrue(page.contains(">12.3400</td>"));
            assertEquals(302, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPP1&unitPrice=20")
                    .statusCode());
            page = get200("/customers/1/pricing");
            assertTrue(page.contains(">20.0000</td>"));
            assertFalse(page.contains(">12.3400</td>"));
            assertEquals(404, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPPX&unitPrice=5").statusCode());
            assertEquals(400, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPP1&unitPrice=abc").statusCode());
            assertEquals(302, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPP1&unitPrice=")
                    .statusCode());
            assertTrue(get200("/customers/1/pricing").contains("No contract prices."));

            // System level + matrix on H2.
            assertEquals(302, post("/system/pricing/level", "_csrf=" + csrf(get200("/"))
                    + "&level=A&mode=fixed&laborRate=150").statusCode());
            assertTrue(get200("/system/pricing?level=A").contains("value=\"150.0000\""));
            assertEquals(400, post("/system/pricing/level", "_csrf=" + csrf(get200("/"))
                    + "&level=A&mode=bogus").statusCode());
            assertEquals(302, post("/system/pricing/matrix", "_csrf=" + csrf(get200("/"))
                    + "&level=A&scope=level&subject=0&matrix=0%2C40").statusCode());
            assertTrue(get200("/system/pricing?level=A").contains("0, 40"));

            // Quote ladder: negotiated > level default; contract > stack.
            assertEquals(302, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=A&partsLevel=A&negotiatedRate=99").statusCode());
            String quote = get200("/system/pricing/quote?customerId=1&kind=labor");
            assertTrue(quote.contains("customer negotiated"));
            assertTrue(quote.contains("99.0000"));
            assertEquals(302, post("/customers/1/pricing", "_csrf=" + csrf(get200("/"))
                    + "&laborLevel=A&partsLevel=A&negotiatedRate=").statusCode());
            quote = get200("/system/pricing/quote?customerId=1&kind=labor");
            assertTrue(quote.contains("level default"));
            assertTrue(quote.contains("150.0000"));
            assertEquals(302, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPP1&unitPrice=12.34")
                    .statusCode());
            quote = get200("/system/pricing/quote?customerId=1&kind=part"
                    + "&partNumber=FXPP1&cost=10");
            assertTrue(quote.contains("contract price"));
            assertTrue(quote.contains("12.3400"));
            assertEquals(302, post("/customers/1/pricing/contract",
                    "_csrf=" + csrf(get200("/")) + "&partNumber=FXPP1&unitPrice=")
                    .statusCode());
            var fallback = get("/system/pricing/quote?customerId=1&kind=part"
                    + "&partNumber=FXPP1&cost=10");
            assertEquals(400, fallback.statusCode());
            assertTrue(fallback.body().contains("No positive fixed price"));

            // Quote guards.
            assertEquals(400, get("/system/pricing/quote").statusCode());
            assertEquals(400, get("/system/pricing/quote?customerId=1&kind=bogus")
                    .statusCode());
            assertEquals(400, get("/system/pricing/quote?customerName=zzznomatch"
                    + "&kind=part").statusCode());
            assertEquals(404, get("/system/pricing/quote?customerId=999999999"
                    + "&kind=part&partNumber=FXPP1&cost=10").statusCode());
        }
    }
}

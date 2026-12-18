package net.errs.portable;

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
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** fx-probe-estimates-module on the DEFAULT portable profile (in-memory
 *  H2 MODE=MySQL, --experiment launch, app-POST seeding — the
 *  EngineOnboardingTest/BankingWidthPortableTest helper pattern): the
 *  estimates width caps and the F9 edge parse must hold on H2 exactly
 *  as on the disposable MySQL. H2 lets CLOB/TEXT carry what MySQL
 *  rejects at 65535 bytes, so the caps must be service-side — this
 *  test proves they are (over-width shapes surface as labelled 400s,
 *  exactly-at-width persists, and the write ladder — create, line,
 *  detail, print, convert, delete — runs end to end on H2). The
 *  dev-profile twin is EstimatePageProbeTest; the live 12-route
 *  battery is in FX-ESTIMATES-MODULE.md. */
class EstimateWidthPortableTest {

    private static final String OVER_WIDTH_QTY = "1234567890123456";
    private static final String AT_WIDTH_QTY = "99999999999999";
    private static final String OVER_WIDTH_PRICE = "12345678901234567";
    private static final String AT_WIDTH_PRICE = "999999999999999";

    @TempDir
    Path dir;
    private final String token = UUID.randomUUID().toString();
    private URI base;
    private HttpClient browser;
    private String csrf;

    private ServletWebServerApplicationContext launch() {
        var app = new SpringApplication(ErrsApplication.class);
        var context = (ServletWebServerApplicationContext) app.run(
                "--spring.profiles.active=portable", "--server.address=127.0.0.1",
                "--server.port=0", "--errs.open-browser=false",
                "--errs.setup-token=" + token,
                "--bookshelf.path=" + dir.resolve("books"),
                "--bookshelf.preview-cache.path=" + dir.resolve("cache"),
                "--experiment");
        base = URI.create("http://127.0.0.1:"
                + context.getWebServer().getPort());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .build();
        return context;
    }

    private HttpResponse<String> send(String path, String type, byte[] body)
            throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null) {
            request.header("Content-Type", type);
            if (csrf != null) {
                // pre-setup pages carry the token as a form field only;
                // the header applies once the authenticated page token
                // has been extracted
                request.header("X-CSRF-TOKEN", csrf);
            }
            request.POST(HttpRequest.BodyPublishers.ofByteArray(body));
        }
        return browser.send(request.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(path, null, null);
    }

    private String get200(String path) throws Exception {
        HttpResponse<String> response = get(path);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private String csrfToken() throws Exception {
        if (csrf == null) {
            Matcher match = Pattern.compile(
                    "name=\"_csrf\" value=\"([^\"]+)\"")
                    .matcher(get200("/estimates"));
            assertTrue(match.find(), "a CSRF token renders");
            csrf = match.group(1);
        }
        return csrf;
    }

    private HttpResponse<String> postForm(String path, String fields)
            throws Exception {
        return send(path, "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> postJson(String path, String json)
            throws Exception {
        return send(path, "application/json",
                json.getBytes(StandardCharsets.UTF_8));
    }

    private void setupAndSkip() throws Exception {
        Matcher setupCsrf = Pattern.compile(
                "name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(get200("/setup"));
        assertTrue(setupCsrf.find(), "the setup page renders a CSRF token");
        String fields = "_csrf=" + setupCsrf.group(1)
                + "&username=test&shopName=FXEstW"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, postForm("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        Matcher skipCsrf = Pattern.compile(
                "name=\"_csrf\" value=\"([^\"]+)\"").matcher(prompt);
        assertTrue(skipCsrf.find(), "the import prompt renders a token");
        assertEquals(302, postForm("/setup/import/skip",
                "_csrf=" + skipCsrf.group(1)).statusCode());
        // the login may rotate the session CSRF token — re-extract
        // from an authenticated page on the next csrfToken() call
        csrf = null;
    }

    private static String repeat(char c, int n) {
        return String.valueOf(c).repeat(n);
    }

    private static String json(String... pairs) {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) {
                b.append(',');
            }
            b.append('"').append(pairs[i]).append("\":\"")
                    .append(pairs[i + 1]).append('"');
        }
        return b.append('}').toString();
    }

    @Test
    void estimatesWidthCapsAndWriteLadderOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();
            // prime the authenticated-page token: JSON bodies cannot
            // carry the _csrf field, so the header carries it from here
            csrfToken();

            // ---- fixture floor: a customer through the API surface ----
            HttpResponse<String> cust = postJson("/api/v1/customers",
                    json("customerKind", "business",
                            "companyName", "FXEstW Portable Co"));
            assertEquals(201, cust.statusCode(), cust.body());
            Matcher custId = Pattern.compile("\"customerId\":(\\d+)")
                    .matcher(cust.body());
            assertTrue(custId.find(), "the API customer renders an id");
            String customer = custId.group(1);

            // ---- F4 text widths: 51 rejected / 50 persists on H2 ----
            assertEquals(400, postJson("/api/v1/estimates", json(
                    "customerId", customer,
                    "estimateNumber", repeat('N', 51))).statusCode());
            HttpResponse<String> at = postJson("/api/v1/estimates", json(
                    "customerId", customer,
                    "estimateNumber", repeat('N', 50),
                    "problem", "at-width probe"));
            assertEquals(200, at.statusCode(), at.body());

            // ---- F4 problem TEXT: 70000 rejected / 65535 persists ----
            assertEquals(400, postJson("/api/v1/estimates", json(
                    "customerId", customer,
                    "estimateNumber", "FXESTW-PW1",
                    "problem", repeat('P', 70000))).statusCode());
            HttpResponse<String> pw = postJson("/api/v1/estimates", json(
                    "customerId", customer,
                    "estimateNumber", "FXESTW-PW2",
                    "problem", repeat('P', 65535)));
            assertEquals(200, pw.statusCode(), pw.body());

            // ---- the write ladder on the at-width estimate ----
            Matcher estId = Pattern.compile("\"estimateId\":(\\d+)")
                    .matcher(at.body());
            assertTrue(estId.find(), "the estimate renders an id");
            String est = estId.group(1);

            // ---- F4 line widths: description TEXT + money decimals ----
            assertEquals(400, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "description", repeat('D', 70000),
                    "quantity", "1", "unitPrice", "1")).statusCode());
            assertEquals(200, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "description", repeat('D', 65535),
                    "quantity", "1", "unitPrice", "1")).statusCode());
            assertEquals(400, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "description", "qty over",
                    "quantity", OVER_WIDTH_QTY, "unitPrice", "1"))
                    .statusCode());
            assertEquals(200, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "description", "qty at",
                    "quantity", AT_WIDTH_QTY, "unitPrice", "1"))
                    .statusCode());
            assertEquals(400, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "description", "price over",
                    "quantity", "1", "unitPrice", OVER_WIDTH_PRICE))
                    .statusCode());
            assertEquals(200, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "description", "price at",
                    "quantity", "1", "unitPrice", AT_WIDTH_PRICE))
                    .statusCode());
            // F7 class: the NOT NULL description is required on H2 too
            assertEquals(400, postJson("/api/v1/estimates/" + est
                    + "/lines", json("kind", "fee",
                    "quantity", "1", "unitPrice", "1")).statusCode());

            // ---- F9: the convert tax rate is an edge parse on H2 ----
            assertEquals(400, postJson("/api/v1/estimates/" + est
                    + "/convert", json("taxRate", "abc")).statusCode());

            // ---- page ladder: create via the form, detail, print ----
            String pageEst = redirectEstimate(postForm("/estimates",
                    "customerId=" + customer
                            + "&problem=FXEstW page ladder"));
            assertEquals(302, postForm("/estimates/" + pageEst
                    + "/lines", "kind=labor&description=FXEstW page line"
                    + "&quantity=2&unitPrice=50&taxable=false").statusCode(),
                    "the page line form binds on H2");
            String detail = get200("/estimates/" + pageEst);
            assertTrue(detail.contains("100.00"),
                    "the H2 detail total is engine-computed (2 x 50)");
            assertTrue(get200("/estimates/" + pageEst + "/print")
                    .contains("100.00"),
                    "the H2 print document carries the total");
            // convert + delete on H2
            HttpResponse<String> conv = postForm("/estimates/" + pageEst
                    + "/convert", "woNumber=&employeeId=&taxRate=0.07");
            assertEquals(302, conv.statusCode(), conv.body());
            assertTrue(conv.headers().firstValue("location").orElseThrow()
                    .matches(".*/workorders/\\d+"),
                    "the H2 conversion redirects to a WO");
            String draft = redirectEstimate(postForm("/estimates",
                    "customerId=" + customer + "&problem=FXEstW delete"));
            assertEquals(302, postForm("/estimates/" + draft + "/delete",
                    "").statusCode(), "the H2 delete path binds");
            assertEquals(404, get("/estimates/" + draft).statusCode(),
                    "the deleted estimate is gone on H2");
            // the list renders the fixtures
            assertTrue(get200("/estimates").contains("FXEstW"),
                    "the estimates list renders on H2");
        }
    }

    /** POST a page form that redirects to a new estimate; return the id. */
    private String redirectEstimate(HttpResponse<String> response) {
        assertEquals(302, response.statusCode(), response.body());
        Matcher m = Pattern.compile("/estimates/(\\d+)")
                .matcher(response.headers().firstValue("location")
                        .orElseThrow());
        assertTrue(m.find(), "the redirect targets an estimate");
        return m.group(1);
    }
}

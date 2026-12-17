package net.errs.portable;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.regex.*;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

/**
 * fx-portable-filter-audit F8: the GL API date-range filter
 * (GET /api/v1/accounting/gl?from=&to=) bound the raw query strings
 * against the DATE entry_date slots — MySQL coerced garbage silently
 * (empty result), H2 threw a per-row conversion error (Invariant 500).
 * The seeded fixture entry below is what makes the divergence fire:
 * a zero-row probe never evaluates the comparison and hides the bug.
 * Pins the single 400 contract on the portable profile.
 */
class PortableGlFilterTest {
    @TempDir Path dir;
    private final String token = UUID.randomUUID().toString();
    private URI base;
    private HttpClient browser;

    private void launch(String storage) {
        var app = new SpringApplication(ErrsApplication.class);
        var context = (ServletWebServerApplicationContext) app.run(
                "--spring.profiles.active=portable", "--server.address=127.0.0.1", "--server.port=0",
                "--errs.open-browser=false", "--errs.setup-token=" + token,
                "--bookshelf.path=" + dir.resolve("books"), "--bookshelf.preview-cache.path=" + dir.resolve("cache"),
                storage);
        base = URI.create("http://127.0.0.1:" + context.getWebServer().getPort());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    }

    private HttpResponse<String> send(String path, String type, byte[] body,
                                      String csrfHeader) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (csrfHeader != null)
            request.header("X-CSRF-TOKEN", csrfHeader);
        if (body != null)
            request.header("Content-Type", type).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String get(String path) throws Exception {
        var response = send(path, null, null, null);
        assertEquals(200, response.statusCode(), path + ": " + response.body());
        return response.body();
    }

    private int status(String path) throws Exception {
        return send(path, null, null, null).statusCode();
    }

    private String csrfForm(String html) {
        var match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private HttpResponse<String> post(String path, String fields) throws Exception {
        return send(path, "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8), null);
    }

    private String setup() throws Exception {
        String fields = "_csrf=" + csrfForm(get("/setup")) + "&username=test&shopName=TestShop"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        return csrfForm(prompt);
    }

    /** Experiment DB + setup + one posted GL adjustment against the
     *  seeded chart of accounts: the fixture row that makes the raw
     *  String -> DATE divergence fire on H2. */
    private void seed() throws Exception {
        launch("--experiment");
        String csrf = setup();
        assertEquals(302, post("/setup/import/skip", "_csrf=" + csrf).statusCode());
        // the portable baseline seeds 13 chart accounts; take the first two
        String chart = get("/api/v1/accounting/chart");
        var ids = Pattern.compile("\"id\":(\\d+)").matcher(chart);
        assertTrue(ids.find(), "seeded chart of accounts: " + chart);
        long dr = Long.parseLong(ids.group(1));
        assertTrue(ids.find(), "second chart account: " + chart);
        long cr = Long.parseLong(ids.group(1));
        String today = java.time.LocalDate.now().toString();
        String body = "{\"date\":\"" + today + "\",\"reason\":\"FX8P fixture\","
                + "\"lines\":[{\"accountId\":" + dr + ",\"amount\":\"12.34\","
                + "\"debit\":true},{\"accountId\":" + cr + ",\"amount\":\"12.34\","
                + "\"debit\":false}]}";
        String csrfToken = Pattern.compile(
                "name=\"csrf-token\" content=\"([^\"]+)\"").matcher(get("/"))
                .results().findFirst().orElseThrow().group(1);
        var posted = send("/api/v1/accounting/adjustments",
                "application/json", body.getBytes(StandardCharsets.UTF_8),
                csrfToken);
        assertEquals(200, posted.statusCode(), posted.body());
    }

    @Test void glDateFilterRejectsGarbageWith400OnPortable() throws Exception {
        seed();
        // the fixture entry is visible through the API (zero-row probe
        // would hide the divergence)
        String today = java.time.LocalDate.now().toString();
        String baseline = get("/api/v1/accounting/gl?from=" + today
                + "&to=" + today);
        assertTrue(baseline.contains("FX8P fixture"),
                "seeded GL entry lists through the API: " + baseline);
        // garbage on either bound: one 400 contract, both profiles
        assertEquals(400, status("/api/v1/accounting/gl?from=abc"),
                "non-date from bound against a DATE slot");
        assertEquals(400, status("/api/v1/accounting/gl?to=not-a-date"),
                "non-date to bound against a DATE slot");
        // valid ranges keep working: the inclusive window matches the
        // fixture, a disjoint window stays empty
        String wide = get("/api/v1/accounting/gl?from=2000-01-01&to=2999-12-31");
        assertTrue(wide.contains("FX8P fixture"), "fixture inside the window");
        String disjoint = get("/api/v1/accounting/gl?from=1999-01-01&to=1999-12-31");
        assertFalse(disjoint.contains("FX8P fixture"), "fixture outside the window");
        // the house from/to contract (Boundary.dateRange, QA-OFFICE F1):
        // an inverted range is a 400, never a silently empty page
        assertEquals(400, status("/api/v1/accounting/gl?from=2026-12-31&to=2026-12-01"),
                "inverted range");
    }
}

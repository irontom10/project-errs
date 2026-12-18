package net.errs.portable;

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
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

/** fx-fix-oc-notes-width on the DEFAULT portable profile: the
 *  customers.notes / customers.internal_comments TEXT byte cap
 *  (65535 BYTES) must hold on H2 MODE=MySQL exactly as on the
 *  disposable MySQL — over-width CJK input is a labelled 400 on
 *  create AND update, exactly-at-width input still persists. The
 *  dev-profile twin is CustomerNotesWidthTest; the OC-form pin flip
 *  lives in WoAuxSurfacesProbeTest. Fresh in-memory shop per launch
 *  (--experiment), seeded through the app surfaces per the
 *  portable-battery lesson (CustomerPricingPortableTest pattern). */
class CustomerNotesWidthPortableTest {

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
        HttpResponse<String> response = get(path);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private String csrf(String html) {
        Matcher match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private HttpResponse<String> post(String path, String fields)
            throws Exception {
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

    /** 21845 CJK chars = 65535 UTF-8 bytes; +1 ASCII = 65536 BYTES but
     *  only 21846 CHARACTERS — a char-count cap would leak through. */
    private static String overWidthBytes() {
        String s = "\u6f22".repeat(21845) + "X";
        assertEquals(65536,
                s.getBytes(StandardCharsets.UTF_8).length,
                "the payload must be 65536 UTF-8 bytes");
        return s;
    }

    /** Exactly at the TEXT width: 21845 CJK chars = 65535 bytes. */
    private static String exactlyAtWidth() {
        String s = "\u6f22".repeat(21845);
        assertEquals(65535,
                s.getBytes(StandardCharsets.UTF_8).length,
                "the payload must be exactly 65535 UTF-8 bytes");
        return s;
    }

    private String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String businessFields(String company) {
        return "customerKind=business&companyName=" + enc(company);
    }

    /** Creates a customer and returns its id from the redirect. */
    private long createCustomer(String company, String notes,
            String comments) throws Exception {
        String fields = "_csrf=" + csrf(get200("/"))
                + "&" + businessFields(company)
                + (notes == null ? "" : "&notes=" + enc(notes))
                + (comments == null ? "" : "&internalComments="
                        + enc(comments));
        HttpResponse<String> response = post("/customers", fields);
        assertEquals(302, response.statusCode(),
                "the baseline create must succeed on H2");
        Matcher id = Pattern.compile("/customers/(\\d+)")
                .matcher(response.headers().firstValue("location")
                        .orElse(""));
        assertTrue(id.find(), "redirect must carry the new customer id");
        return Long.parseLong(id.group(1));
    }

    @Test
    void customerNotesWidthCapOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();

            // Over-width CJK on BOTH TEXT columns, create path: the
            // 65535-byte cap must fire before the store (labelled 400,
            // never the observed MySQL 1406 -> Invariant 500 shape,
            // and never a silent H2 CLOB pass).
            HttpResponse<String> r = post("/customers",
                    "_csrf=" + csrf(get200("/"))
                    + "&" + businessFields("FXNotesWidthN")
                    + "&notes=" + enc(overWidthBytes()));
            assertEquals(400, r.statusCode(),
                    "over-width notes must be 400 on H2 too");
            assertTrue(r.body().contains(
                            "notes too long (max 65535 bytes)"),
                    "the refusal names the column and the byte width");

            r = post("/customers",
                    "_csrf=" + csrf(get200("/"))
                    + "&" + businessFields("FXNotesWidthC")
                    + "&internalComments=" + enc(overWidthBytes()));
            assertEquals(400, r.statusCode(),
                    "over-width internal_comments must be 400 on H2 too");
            assertTrue(r.body().contains(
                            "internal comments too long"
                            + " (max 65535 bytes)"),
                    "the refusal names the column and the byte width");

            // Update path: plant a customer, then over-width on both
            // columns must be 400 through the edit form's write path.
            long id = createCustomer("FXNotesWidthU", null, null);
            r = post("/customers/" + id,
                    "_csrf=" + csrf(get200("/"))
                    + "&" + businessFields("FXNotesWidthU")
                    + "&notes=" + enc(overWidthBytes()));
            assertEquals(400, r.statusCode(),
                    "over-width notes on update must be 400 on H2 too");
            assertTrue(r.body().contains(
                    "notes too long (max 65535 bytes)"));
            r = post("/customers/" + id,
                    "_csrf=" + csrf(get200("/"))
                    + "&" + businessFields("FXNotesWidthU")
                    + "&internalComments=" + enc(overWidthBytes()));
            assertEquals(400, r.statusCode(),
                    "over-width internal_comments on update must be "
                            + "400 on H2 too");
            assertTrue(r.body().contains(
                    "internal comments too long (max 65535 bytes)"));

            // Exactly-at-width still persists and round-trips (no
            // over-reject): 21845 CJK chars = 65535 bytes fit TEXT.
            String atWidth = exactlyAtWidth();
            long okId = createCustomer("FXNotesWidthOK", atWidth, atWidth);
            assertTrue(get200("/customers/" + okId)
                    .contains(atWidth),
                    "the exactly-at-width payload must round-trip on H2");
        }
    }
}
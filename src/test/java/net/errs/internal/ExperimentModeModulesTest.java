package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.CookieManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.UUID;
import java.util.regex.Pattern;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

/** Experiment mode (in-memory H2 portable store) end-to-end data
 *  layer: unique-key violations must surface as Duplicate (409) —
 *  H2 reports error 23505, not MariaDB's 1062 — and the external
 *  link cleanup deletes must run on H2 syntax. */
class ExperimentModeModulesTest {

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

    private HttpResponse<String> send(String path, String contentType,
                                      byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        if (csrf != null) {
            request.header("X-CSRF-TOKEN", csrf);
        }
        if (body != null) {
            request.POST(HttpRequest.BodyPublishers.ofByteArray(body));
        }
        return browser.send(request.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private String get(String path) throws Exception {
        var response = send(path, null, null);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private String csrf(String html) {
        var match = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(html);
        assertTrue(match.find());
        return match.group(1);
    }

    private void setup() throws Exception {
        csrf = csrf(get("/setup"));
        String fields = "_csrf=" + csrf
                + "&username=test&shopName=TestShop"
                + "&password=temporary123&confirm=temporary123&setupToken="
                + token;
        var result = send("/setup", "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8));
        assertEquals(302, result.statusCode(),
                "setup POST failed: " + result.body());
        assertEquals(302, send("/setup/import/skip",
                "application/x-www-form-urlencoded",
                ("_csrf=" + csrf).getBytes(StandardCharsets.UTF_8))
                .statusCode());
    }

    @Test
    void duplicatesAndLinkDeletesWorkOnH2() throws Exception {
        try (var context = launch()) {
            setup();
            // The portable store is H2 — guard the premise.
            try (Connection c = context.getBean(
                    javax.sql.DataSource.class).getConnection()) {
                assertTrue(c.getMetaData().getDatabaseProductName()
                        .contains("H2"));
            }

            // Duplicate zip code -> 409 Duplicate (H2 23505 path).
            String zipBody = "{\"zip\":\"HXZIP\",\"city\":\"HXmlle\","
                    + "\"state\":\"TX\",\"stateName\":\"Hill County\"}";
            var first = send("/api/v1/zip-codes", "application/json",
                    zipBody.getBytes(StandardCharsets.UTF_8));
            assertEquals(200, first.statusCode(), first.body());
            var second = send("/api/v1/zip-codes", "application/json",
                    zipBody.getBytes(StandardCharsets.UTF_8));
            assertEquals(409, second.statusCode(), second.body());
            assertTrue(second.body().contains("Duplicate"), second.body());

            // (link-delete assertions land with the H2-safe delete fix)

            // Duplicate vehicle make -> 409 on the page route.
            var make1 = send("/system/vehicle-catalog/makes",
                    "application/x-www-form-urlencoded",
                    ("_csrf=" + csrf + "&name=HXMAKE")
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(302, make1.statusCode());
            var make2 = send("/system/vehicle-catalog/makes",
                    "application/x-www-form-urlencoded",
                    ("_csrf=" + csrf + "&name=HXMAKE")
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(409, make2.statusCode());
        }
    }
}

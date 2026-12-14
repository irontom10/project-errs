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
        return send(path, contentType, body, true);
    }

    private HttpResponse<String> send(String path, String contentType,
                                      byte[] body, boolean withCsrf)
            throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        if (csrf != null && withCsrf) {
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
    void pmiRenderPostsCarryTheCsrfToken() throws Exception {
        try (var context = launch()) {
            setup();
            // The page must render the csrf meta so its render POST
            // can carry the token outside the dev profile (layout/base
            // has no csrf metas of its own).
            String page = get("/internal/pmi/cargo-tractor/page");
            assertTrue(page.contains("name=\"csrf-token\""),
                    "PMI page must render the csrf meta");

            // POST without the token -> CSRF filter 403 ...
            var noToken = send("/internal/pmi/cargo-tractor",
                    "application/json", "{}".getBytes(StandardCharsets.UTF_8),
                    false);
            assertEquals(403, noToken.statusCode(), noToken.body());
            // ... with the token the request clears security. (A 500
            // here is the missing hardcoded template PDF — ups domain,
            // not the CSRF wiring.)
            var withToken = send("/internal/pmi/cargo-tractor",
                    "application/json", "{}".getBytes(StandardCharsets.UTF_8));
            assertTrue(withToken.statusCode() != 403,
                    "token must clear the CSRF filter, got "
                            + withToken.statusCode());

            var fuelNoToken = send("/internal/pmi/fuel-cart",
                    "application/json", "{}".getBytes(StandardCharsets.UTF_8),
                    false);
            assertEquals(403, fuelNoToken.statusCode(), fuelNoToken.body());
        }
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

            // Zip delete removes the external link row (H2-safe
            // single-table delete with a bound entity type).
            long zipId = Long.parseLong(first.body()
                    .replaceAll("\\D+", ""));
            try (Connection c = context.getBean(
                    javax.sql.DataSource.class).getConnection()) {
                try (var ps = c.prepareStatement(
                        "INSERT INTO external_systems (system_code,"
                        + " display_name, system_kind) VALUES (?,?,?)")) {
                    ps.setString(1, "hist");
                    ps.setString(2, "HIST");
                    ps.setString(3, "legacy");
                    ps.executeUpdate();
                }
                long systemId;
                try (var ps = c.prepareStatement(
                        "SELECT external_system_id FROM external_systems"
                        + " WHERE system_code='hist'");
                     var rs = ps.executeQuery()) {
                    rs.next();
                    systemId = rs.getLong(1);
                }
                try (var ps = c.prepareStatement(
                        "INSERT INTO external_record_links (external_system_id,"
                        + " entity_type, local_id, external_table,"
                        + " external_id) VALUES (?, 'zip_code', ?,"
                        + " 'tblZipCodes', '1')")) {
                    ps.setLong(1, systemId);
                    ps.setLong(2, zipId);
                    ps.executeUpdate();
                }
            }
            assertEquals(200, send("/api/v1/zip-codes/" + zipId + "/delete",
                    "application/x-www-form-urlencoded", new byte[0])
                    .statusCode());
            try (Connection c = context.getBean(
                    javax.sql.DataSource.class).getConnection();
                 var ps = c.prepareStatement(
                         "SELECT COUNT(*) FROM external_record_links"
                         + " WHERE entity_type='zip_code' AND local_id=?")) {
                ps.setLong(1, zipId);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(0, rs.getInt(1));
                }
            }

            // Duplicate vehicle make -> 409 on the page route; make
            // delete removes its link row too.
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
            long makeId;
            try (Connection c = context.getBean(
                    javax.sql.DataSource.class).getConnection();
                 var ps = c.prepareStatement(
                         "SELECT make_id FROM vehicle_makes"
                         + " WHERE name='HXMAKE'");
                 var rs = ps.executeQuery()) {
                rs.next();
                makeId = rs.getLong(1);
            }
            try (Connection c = context.getBean(
                    javax.sql.DataSource.class).getConnection();
                 var ps = c.prepareStatement(
                         "INSERT INTO external_record_links (external_system_id,"
                         + " entity_type, local_id, external_table,"
                         + " external_id)"
                         + " SELECT external_system_id, 'vehicle_make', ?,"
                         + " 'tblMakes', '1' FROM external_systems"
                         + " WHERE system_code='hist'")) {
                ps.setLong(1, makeId);
                ps.executeUpdate();
            }
            assertEquals(302, send(
                    "/system/vehicle-catalog/makes/" + makeId + "/delete",
                    "application/x-www-form-urlencoded",
                    ("_csrf=" + csrf).getBytes(StandardCharsets.UTF_8))
                    .statusCode());
            try (Connection c = context.getBean(
                    javax.sql.DataSource.class).getConnection();
                 var ps = c.prepareStatement(
                         "SELECT COUNT(*) FROM external_record_links"
                         + " WHERE entity_type='vehicle_make'"
                         + " AND local_id=?")) {
                ps.setLong(1, makeId);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(0, rs.getInt(1));
                }
            }
        }
    }
}

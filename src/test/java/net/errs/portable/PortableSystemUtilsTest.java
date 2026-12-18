package net.errs.portable;

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.errs.ErrsApplication;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * fx-probe-system-utils portable battery: the system-utils cluster
 * (attachments, starting numbers, payment types, bookshelf) on the
 * DEFAULT profile — in-memory H2 via --experiment, seeded through the
 * app's own POST routes (EngineOnboardingTest helper pattern).
 * Proves both QA defects profile-neutral: the content_type width cap
 * (H2 22001 family) and the bookshelf escape-path 400 contract; plus
 * the F4/F7/F8/F9 edges and the H2 upsert path for starting numbers.
 */
class PortableSystemUtilsTest {

    @TempDir
    Path dir;
    private final String token = UUID.randomUUID().toString();
    private URI base;
    private HttpClient browser;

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
        return context;
    }

    private HttpResponse<byte[]> sendBytes(String path, String type,
                                           byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null) {
            request.header("Content-Type", type)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        }
        return browser.send(request.build(), BodyHandlers.ofByteArray());
    }

    private String get(String path) throws Exception {
        var response = sendBytes(path, null, null);
        assertEquals(200, response.statusCode(), path);
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private String csrf(String html) {
        Matcher match = Pattern
                .compile("name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(html);
        assertTrue(match.find(), "CSRF token on " + base);
        return match.group(1);
    }

    private HttpResponse<byte[]> post(String path, String fields)
            throws Exception {
        return sendBytes(path, "application/x-www-form-urlencoded",
                fields.getBytes(StandardCharsets.UTF_8));
    }

    private String setup() throws Exception {
        String fields = "_csrf=" + csrf(get("/setup"))
                + "&username=test&shopName=SystemUtilsShop"
                + "&password=temporary123&confirm=temporary123"
                + "&setupToken=" + token;
        assertEquals(302, post("/setup", fields).statusCode());
        assertTrue(get("/setup/import").contains("Would you like to import"));
        assertEquals(302, post("/setup/import/skip",
                "_csrf=" + csrf(get("/setup/import"))).statusCode());
        assertTrue(get("/").contains("Experiment mode"));
        return null;
    }

    /** One multipart POST with _csrf + arbitrary string fields + file. */
    private HttpResponse<byte[]> upload(String path, String csrf,
                                        java.util.Map<String, String> fields,
                                        String filename, String contentType,
                                        byte[] content) throws Exception {
        String boundary = "errs-" + UUID.randomUUID();
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write(("--" + boundary + "\r\nContent-Disposition: form-data;"
                + " name=\"_csrf\"\r\n\r\n" + csrf + "\r\n").getBytes());
        for (var e : fields.entrySet()) {
            bytes.write(("--" + boundary + "\r\nContent-Disposition:"
                    + " form-data; name=\"" + e.getKey() + "\"\r\n\r\n"
                    + e.getValue() + "\r\n").getBytes());
        }
        bytes.write(("--" + boundary + "\r\nContent-Disposition:"
                + " form-data; name=\"file\"; filename=\"" + filename
                + "\"\r\nContent-Type: " + contentType + "\r\n\r\n")
                .getBytes());
        bytes.write(content);
        bytes.write(("\r\n--" + boundary + "--\r\n").getBytes());
        return browser.send(HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type",
                        "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(
                        bytes.toByteArray()))
                .build(), BodyHandlers.ofByteArray());
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Test
    void systemUtilsClusterOnPortableH2() throws Exception {
        // bookshelf fixture BEFORE launch (the service indexes at
        // construction — QA-5: ground truth first, entries real).
        Files.createDirectories(dir.resolve("books"));
        byte[] book = "portable bookshelf payload\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("books/manual.txt"), book);

        String oldDataDir = System.getProperty("errs.data-dir");
        System.setProperty("errs.data-dir",
                dir.resolve("store").toString());
        try (var context = launch()) {
            setup();
            var shop = context.getBean(ShopContext.class);
            long shopId = shop.shopId();
            var ds = context.getBean(javax.sql.DataSource.class);

            // ---- seed one customer through the app's own route
            assertEquals(302, post("/customers", "_csrf=" + csrf(get("/"))
                    + "&customerKind=business&companyName="
                    + urlEncode("PortableSystemUtils")).statusCode());
            long customerId;
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "SELECT customer_id FROM customers"
                         + " WHERE company_name = ?")) {
                ps.setString(1, "PortableSystemUtils");
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "customer fixture seeded");
                    customerId = rs.getLong(1);
                }
            }

            // ---- ATTACHMENTS (upload -> list -> download -> delete)
            assertEquals(200, sendBytes("/system/attachments", null, null)
                    .statusCode());
            byte[] payload = "portable attachment payload".getBytes(
                    StandardCharsets.UTF_8);
            var up = upload("/system/attachments",
                    csrf(get("/system/attachments?entityType=customer"
                            + "&entityId=" + customerId)),
                    java.util.Map.of("entityType", "customer",
                            "entityId", String.valueOf(customerId)),
                    "proof.txt", "text/plain", payload);
            assertEquals(302, up.statusCode());
            String location = up.headers().firstValue("location")
                    .orElseThrow();
            assertTrue(location.contains("uploaded="), location);
            long attId = Long.parseLong(location.substring(
                    location.lastIndexOf('=') + 1));
            assertTrue(get("/system/attachments?entityType=customer"
                    + "&entityId=" + customerId).contains("proof.txt"));
            var dl = sendBytes("/system/attachments/" + attId + "/file",
                    null, null);
            assertEquals(200, dl.statusCode());
            assertArrayEquals(payload, dl.body(), "byte-exact download");
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "SELECT content_type, sha256, size_bytes"
                         + " FROM attachments WHERE attachment_id = ?")) {
                ps.setLong(1, attId);
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("text/plain", rs.getString(1));
                    assertEquals(payload.length, rs.getInt(3));
                    assertEquals(java.util.HexFormat.of()
                            .formatHex(java.security.MessageDigest
                                    .getInstance("SHA-256").digest(payload)),
                            rs.getString(2));
                }
            }

            // F4/D2 on H2: the csv text/* exception + a 101-char
            // declared type — the width cap holds on H2 too.
            String wide = "text/" + "z".repeat(96);
            var wideUp = upload("/system/attachments",
                    csrf(get("/system/attachments?entityType=customer"
                            + "&entityId=" + customerId)),
                    java.util.Map.of("entityType", "customer",
                            "entityId", String.valueOf(customerId)),
                    "wide.csv", wide, "a,b\n".getBytes());
            assertEquals(302, wideUp.statusCode());
            String wideLoc = wideUp.headers().firstValue("location")
                    .orElseThrow();
            assertTrue(wideLoc.contains("uploaded="), wideLoc);
            long wideId = Long.parseLong(
                    wideLoc.substring(wideLoc.lastIndexOf('=') + 1));
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "SELECT LENGTH(content_type) FROM attachments"
                         + " WHERE attachment_id = ?")) {
                ps.setLong(1, wideId);
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(100, rs.getInt(1),
                            "content type capped at the column width");
                }
            }

            // guards: zero-byte 400, unknown entity 404, garbage type 400
            String csrfNow = csrf(get("/system/attachments?entityType="
                    + "customer&entityId=" + customerId));
            assertEquals(400, upload("/system/attachments", csrfNow,
                    java.util.Map.of("entityType", "customer",
                            "entityId", String.valueOf(customerId)),
                    "empty.txt", "text/plain", new byte[0]).statusCode());
            assertEquals(404, upload("/system/attachments", csrfNow,
                    java.util.Map.of("entityType", "customer",
                            "entityId", "999999999"),
                    "orphan.txt", "text/plain",
                    "x".getBytes()).statusCode());
            assertEquals(400, upload("/system/attachments", csrfNow,
                    java.util.Map.of("entityType", "mystery",
                            "entityId", String.valueOf(customerId)),
                    "bad.txt", "text/plain", "x".getBytes()).statusCode());

            // delete both: rows + bytes gone
            assertEquals(302, post("/system/attachments/" + attId
                    + "/delete", "_csrf=" + csrfNow).statusCode());
            assertEquals(302, post("/system/attachments/" + wideId
                    + "/delete", "_csrf=" + csrfNow).statusCode());
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "SELECT COUNT(*) FROM attachments"
                         + " WHERE shop_id = ?")) {
                ps.setLong(1, shopId);
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1), "attachment rows gone");
                }
            }
            long files;
            try (var s = Files.list(
                    dir.resolve("store/attachments/" + shopId))) {
                files = s.count();
            } catch (java.nio.file.NoSuchFileException e) {
                files = 0;
            }
            assertEquals(0, files, "stored bytes gone (no orphans)");

            // ---- STARTING NUMBERS (upsert round trip + edges)
            String snPage = get("/system/starting-numbers");
            for (String kind : new String[]{"workorders", "estimates",
                    "customers", "vehicles", "employees", "ocsales"}) {
                assertTrue(snPage.contains("id=\"start-" + kind + "\""),
                        "form for " + kind);
            }
            assertEquals(302, post("/system/starting-numbers",
                    "_csrf=" + csrf(snPage) + "&kind=workorders"
                    + "&startValue=777").statusCode());
            assertTrue(get("/system/starting-numbers?saved=workorders")
                    .contains("value=\"777\""), "cell shows 777");
            // idempotent re-save: the H2 upsert keeps ONE row
            assertEquals(302, post("/system/starting-numbers",
                    "_csrf=" + csrf(get("/system/starting-numbers"))
                    + "&kind=workorders&startValue=777").statusCode());
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "SELECT COUNT(*) FROM starting_numbers"
                         + " WHERE shop_id = ? AND kind = 'workorders'")) {
                ps.setLong(1, shopId);
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1),
                            "upsert keeps a single row on H2");
                }
            }
            assertEquals(400, post("/system/starting-numbers",
                    "_csrf=" + csrf(get("/system/starting-numbers"))
                    + "&kind=nope&startValue=5").statusCode());
            assertEquals(400, post("/system/starting-numbers",
                    "_csrf=" + csrf(get("/system/starting-numbers"))
                    + "&kind=workorders&startValue=abc").statusCode());
            assertEquals(400, post("/system/starting-numbers",
                    "_csrf=" + csrf(get("/system/starting-numbers"))
                    + "&kind=workorders&startValue=-1").statusCode());
            assertEquals(400, post("/system/starting-numbers",
                    "_csrf=" + csrf(get("/system/starting-numbers"))
                    + "&kind=workorders&startValue=10000000000"
                    ).statusCode());
            assertEquals(302, post("/system/starting-numbers",
                    "_csrf=" + csrf(get("/system/starting-numbers"))
                    + "&kind=workorders&startValue=9999999999"
                    ).statusCode());
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "DELETE FROM starting_numbers WHERE shop_id = ?")) {
                ps.setLong(1, shopId);
                ps.executeUpdate();
            }

            // ---- PAYMENT TYPES (positional list on shop_preferences)
            String ptPage = get("/accounting/payment-types");
            assertTrue(ptPage.contains("Add a payment term"));
            assertEquals(302, post("/accounting/payment-types",
                    "_csrf=" + csrf(ptPage) + "&code=FXPT-30").statusCode());
            assertEquals(302, post("/accounting/payment-types",
                    "_csrf=" + csrf(get("/accounting/payment-types"))
                    + "&code=FXPT-N30").statusCode());
            String ptHtml = get("/accounting/payment-types");
            assertEquals(java.util.List.of("FXPT-30", "FXPT-N30"),
                    codeCells(ptHtml), "maintained order");
            assertEquals(400, post("/accounting/payment-types",
                    "_csrf=" + csrf(ptHtml) + "&code=FXPT-30").statusCode(),
                    "duplicate rejected");
            assertEquals(400, post("/accounting/payment-types",
                    "_csrf=" + csrf(ptHtml) + "&code="
                    + "x".repeat(51)).statusCode(), "width cap 50");
            assertEquals(302, post("/accounting/payment-types",
                    "_csrf=" + csrf(ptHtml) + "&code="
                    + "y".repeat(50)).statusCode(), "at width accepted");
            // rename in place preserves position
            assertEquals(302, post("/accounting/payment-types/1",
                    "_csrf=" + csrf(get("/accounting/payment-types"))
                    + "&code=FXPT-MID").statusCode());
            ptHtml = get("/accounting/payment-types");
            assertEquals(java.util.List.of("FXPT-30", "FXPT-MID",
                    "y".repeat(50)), codeCells(ptHtml));
            // F8: the raw String slot round-trips through H2
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "SELECT pref_value FROM shop_preferences"
                         + " WHERE shop_id = ? AND pref_key ="
                         + " 'paymentTermsList'")) {
                ps.setLong(1, shopId);
                try (var rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("FXPT-30|FXPT-MID|" + "y".repeat(50),
                            rs.getString(1));
                }
            }
            // delete shifts positions; emptying restores the fallback
            assertEquals(302, post("/accounting/payment-types/0/delete",
                    "_csrf=" + csrf(ptHtml)).statusCode());
            ptHtml = get("/accounting/payment-types");
            assertEquals(java.util.List.of("FXPT-MID", "y".repeat(50)),
                    codeCells(ptHtml));
            try (Connection c = ds.getConnection();
                 var ps = c.prepareStatement(
                         "DELETE FROM shop_preferences WHERE shop_id = ?"
                         + " AND pref_key = 'paymentTermsList'")) {
                ps.setLong(1, shopId);
                ps.executeUpdate();
            }

            // ---- BOOKSHELF (seeded root, file download, D1 contract)
            String bsHtml = get("/internal/util/books");
            assertTrue(bsHtml.contains("manual.txt"), "bookshelf lists");
            var file = sendBytes("/internal/util/books/file?path=manual.txt",
                    null, null);
            assertEquals(200, file.statusCode());
            assertArrayEquals(book, file.body(), "book byte-exact");
            assertEquals(400, sendBytes(
                    "/internal/util/books?path=" + urlEncode("../escape"),
                    null, null).statusCode(),
                    "D1 on H2: escape path is 400, not 500");
            assertEquals(404, sendBytes(
                    "/internal/util/books/file?path="
                    + urlEncode("__nope__.txt"), null, null).statusCode());
            String search = get("/internal/util/books?q=zzznomatch");
            assertTrue(search.contains("No items matched")
                    || search.contains("0 matches"), "negative control");
            String hit = get("/internal/util/books?q=manual");
            assertTrue(hit.contains("1 matches"), "search hit");
        } finally {
            if (oldDataDir == null) {
                System.clearProperty("errs.data-dir");
            } else {
                System.setProperty("errs.data-dir", oldDataDir);
            }
        }
    }

    /** Payment-type row inputs in rendered order (the add form has no
     *  value attribute, so only maintained rows match). */
    private static java.util.List<String> codeCells(String html) {
        return Pattern.compile(
                "name=\"code\"[^>]*?value=\"([^\"]*)\"")
                .matcher(html).results()
                .map(m -> m.group(1)).toList();
    }
}

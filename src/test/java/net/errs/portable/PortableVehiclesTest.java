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

/** QA lane fx-probe-vehicles: the vehicles module (assets +
 *  asset_customer_links) on the DEFAULT portable profile (in-memory
 *  H2, --experiment launch, app-POST seeding — the EngineOnboardingTest
 *  helper pattern). Proves the whole read/write ladder on H2: grid
 *  reads (global + per-customer scope, q search), the create/edit/
 *  links/transfer/end write ladder with the F7/F9/F14 edge classes,
 *  the /api/v1/vehicles JSON family, and the vehicle catalog tabs —
 *  the dev-profile twins are VehicleGridTest/VehicleWritePathTest/
 *  VehicleCatalogGridTest and the live 96-check battery is in
 *  FX-VEHICLES.md. */
class PortableVehiclesTest {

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

    private HttpResponse<String> postJson(String path, String json)
            throws Exception {
        // CSRF is enforced on the portable profile; the token travels
        // in the header (JSON bodies cannot carry form parameters).
        var request = HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", csrf(get200("/")))
                .POST(HttpRequest.BodyPublishers.ofByteArray(
                        json.getBytes(StandardCharsets.UTF_8)));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void setupAndSkip() throws Exception {
        String fields = "_csrf=" + csrf(get200("/setup"))
                + "&username=test&shopName=FXPortableVeh"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        assertEquals(302, post("/setup/import/skip", "_csrf=" + csrf(prompt)).statusCode());
    }

    @Test
    void vehiclesModuleOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();
            // Fixtures through the app surfaces (fresh in-memory shop:
            // the first customers are ids 1 and 2).
            assertEquals(302, post("/customers", "_csrf=" + csrf(get200("/"))
                    + "&customerKind=business&companyName=FXPV Owner").statusCode());
            assertEquals(302, post("/customers", "_csrf=" + csrf(get200("/"))
                    + "&customerKind=business&companyName=FXPV NewOwner").statusCode());

            // ---- create + owner link (atomic createWithOwner on H2) ----
            var created = post("/vehicles", "_csrf=" + csrf(get200("/"))
                    + "&unitNumber=FXPV-P1&vin=FXPV1&make=Chevrolet"
                    + "&model=Test&year=2001&plate=FXP-1"
                    + "&customerId=1&linkFrom=2026-01-01");
            assertEquals(302, created.statusCode());
            String location = created.headers().firstValue("location").orElse("");
            String id = location.replaceAll(".*/vehicles/", "");
            assertTrue(id.matches("\\d+"), "detail redirect: " + location);

            String detail = get200("/vehicles/" + id);
            assertTrue(detail.contains("FXPV-P1"), "created unit renders");
            assertTrue(detail.contains("value=\"2001\""), "year round-trips");
            assertTrue(detail.contains(">owner</td>"), "owner link renders");
            assertTrue(detail.contains("(open)"), "owner link is open");

            // ---- reads: per-customer scope + global search on H2 ----
            String scoped = get200("/customers/1/vehicles");
            assertTrue(scoped.contains("FXPV-P1"), "per-customer grid shows the link");
            assertTrue(get200("/vehicles?q=FXPV-P1").contains("FXPV-P1"),
                    "q search finds the unit");
            assertTrue(get200("/vehicles?q=zzznomatch").contains("No vehicles match."),
                    "negative control renders the empty state");
            assertEquals(404, get("/vehicles/999999999").statusCode());
            assertEquals(400, get("/customers/abc/vehicles").statusCode());

            // ---- edit round-trip + edge classes ----
            assertEquals(302, post("/vehicles/" + id, "_csrf=" + csrf(get200("/"))
                    + "&unitNumber=FXPV-P1&vin=FXPV1&make=Chevrolet"
                    + "&model=Edited&year=2002&engine=E&transmission=T"
                    + "&plate=FXP-1&plateRegion=NY&color=Red&notes=n")
                    .statusCode());
            detail = get200("/vehicles/" + id);
            assertTrue(detail.contains("value=\"Edited\""), "edit round-trips");
            assertEquals(400, post("/vehicles/" + id, "_csrf=" + csrf(get200("/"))
                    + "&unitNumber=" + "Z".repeat(101) + "&vin=FXPV1")
                    .statusCode());
            assertEquals(400, post("/vehicles/" + id, "_csrf=" + csrf(get200("/"))
                    + "&unitNumber=FXPV-P1&vin=FXPV1&year=abc").statusCode());
            assertEquals(400, post("/vehicles", "_csrf=" + csrf(get200("/"))
                    + "&make=NoIdentifiers").statusCode());

            // ---- links: happy path + F7/F9 edges on H2 ----
            assertEquals(302, post("/vehicles/" + id + "/links",
                    "_csrf=" + csrf(get200("/"))
                    + "&customerId=2&kind=operator&from=2026-02-01").statusCode());
            detail = get200("/vehicles/" + id);
            assertTrue(detail.contains(">operator</td>"), "operator link renders");
            assertEquals(400, post("/vehicles/" + id + "/links",
                    "_csrf=" + csrf(get200("/")) + "&customerId=999999999")
                    .statusCode());
            assertEquals(400, post("/vehicles/" + id + "/links",
                    "_csrf=" + csrf(get200("/"))
                    + "&customerId=2&kind=wizard&from=2026-02-01").statusCode());
            assertEquals(400, post("/vehicles/" + id + "/links",
                    "_csrf=" + csrf(get200("/"))
                    + "&customerId=2&kind=owner&from=2026-03-01&until=2026-02-01")
                    .statusCode());

            // ---- end link (F14 scoping + F16 period check) ----
            Matcher end = Pattern.compile(
                    ">operator</td>.*?/links/(\\d+)/end",
                    Pattern.DOTALL).matcher(detail);
            assertTrue(end.find(), "operator row renders its End form");
            assertEquals(302, post("/vehicles/" + id + "/links/" + end.group(1)
                    + "/end", "_csrf=" + csrf(get200("/"))
                    + "&until=2026-06-01").statusCode());
            detail = get200("/vehicles/" + id);
            assertTrue(detail.contains("2026-06-01"), "end date renders");
            assertEquals(400, post("/vehicles/" + id + "/links/" + end.group(1)
                    + "/end", "_csrf=" + csrf(get200("/")) + "&until=").statusCode());
            assertEquals(404, post("/vehicles/" + id + "/links/999999999/end",
                    "_csrf=" + csrf(get200("/")) + "&until=2026-07-01").statusCode());

            // ---- transfer (legacy frmVehicleTransfer parity on H2) ----
            assertEquals(302, post("/vehicles/" + id + "/transfer",
                    "_csrf=" + csrf(get200("/"))
                    + "&customerId=2&from=2026-09-01").statusCode());
            detail = get200("/vehicles/" + id);
            assertTrue(detail.contains("2026-09-01"),
                    "prior links end at the transfer date");
            assertEquals(1, detail.split("\\(open\\)", -1).length - 1,
                    "exactly one open owner link after the transfer");
            assertEquals(400, post("/vehicles/" + id + "/transfer",
                    "_csrf=" + csrf(get200("/"))
                    + "&customerId=999999999&from=2026-10-01").statusCode());
            assertEquals(400, post("/vehicles/" + id + "/transfer",
                    "_csrf=" + csrf(get200("/"))
                    + "&customerId=1&from=garbage").statusCode());

            // ---- API family (JSON) on H2 ----
            var apiCreate = postJson("/api/v1/vehicles",
                    "{\"unitNumber\":\"FXPV-API\",\"vin\":\"FXPVAPIVIN\"}");
            assertEquals(201, apiCreate.statusCode());
            String apiId = apiCreate.body()
                    .replaceAll(".*\"vehicleId\"\\s*:\\s*(\\d+).*", "$1");
            assertTrue(apiId.matches("\\d+"), "API create returns the id");
            assertEquals(200, get("/api/v1/vehicles/" + apiId).statusCode());
            assertEquals(404, get("/api/v1/vehicles/999999999").statusCode());
            var history = get("/api/v1/vehicles/" + apiId + "/history");
            assertEquals(200, history.statusCode());
            assertTrue(history.body().contains("\"links\"")
                    && history.body().contains("\"serviceHistory\"")
                    && history.body().contains("\"reminders\""));
            var apiLink = postJson("/api/v1/vehicles/" + apiId + "/links",
                    "{\"customerId\":1,\"kind\":\"owner\",\"from\":\"2026-01-01\"}");
            assertEquals(201, apiLink.statusCode());
            String linkId = apiLink.body()
                    .replaceAll(".*\"linkId\"\\s*:\\s*(\\d+).*", "$1");
            assertEquals(200, postJson("/api/v1/vehicles/" + apiId + "/links/"
                    + linkId + "/end", "{\"until\":\"2026-12-31\"}").statusCode());
            assertEquals(400, postJson("/api/v1/vehicles",
                    "{\"make\":\"NoIdentifiers\"}").statusCode());

            // ---- vehicle catalog admin on H2 ----
            assertEquals(302, post("/system/vehicle-catalog/makes",
                    "_csrf=" + csrf(get200("/")) + "&name=FXPV Make").statusCode());
            assertEquals(409, post("/system/vehicle-catalog/makes",
                    "_csrf=" + csrf(get200("/")) + "&name=FXPV Make").statusCode());
            assertEquals(400, post("/system/vehicle-catalog/makes",
                    "_csrf=" + csrf(get200("/")) + "&name=").statusCode());
            assertEquals(400, post("/system/vehicle-catalog/engines",
                    "_csrf=" + csrf(get200("/"))
                    + "&description=" + "X".repeat(51)).statusCode());
            assertEquals(302, post("/system/vehicle-catalog/engines",
                    "_csrf=" + csrf(get200("/")) + "&description=FXPV Engine")
                    .statusCode());
            assertEquals(302, post("/system/vehicle-catalog/transmissions",
                    "_csrf=" + csrf(get200("/"))
                    + "&code=FXPV-T&description=FXPV Trans").statusCode());
            for (String tab : new String[] {"makes", "models", "engines",
                    "transmissions"}) {
                String page = get200("/system/vehicle-catalog?tab=" + tab);
                assertTrue(page.contains("data-live-list"), tab + ": H2 grid");
            }
            assertEquals(400, get("/system/vehicle-catalog?tab=bogus").statusCode());
            assertEquals(404, post("/system/vehicle-catalog/makes/999999999/delete",
                    "_csrf=" + csrf(get200("/"))).statusCode());
        }
    }
}
package net.errs.portable;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.errs.ErrsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** QA lane fx-probe-reminders: the reminders module (maintenance
 *  plans/instances + internal notes) on the DEFAULT portable profile
 *  (in-memory H2, --experiment launch, app-POST seeding — the
 *  EngineOnboardingTest helper pattern). Proves the whole
 *  read/write ladder on H2: the labor generation (plan insert via
 *  generated keys + per-vehicle instances), the instance create ladder
 *  with the F7/F9 edge classes, the grid reads with the shop-scoped
 *  filters and negative controls, the mark-sent ladder (NOW(6) +
 *  idempotency), the /api/v1/reminders JSON family and the empty
 *  internal-notes state — the dev-profile twins are
 *  RemindersGridTest/LaborReminderCreateTest/InternalRemindersGridTest
 *  and the live 21-check battery is in FX-REMINDERS.md. Portable is
 *  single-shop, so the cross-shop plan-lookup isolation is probed on
 *  the dev profile (LaborReminderCreateTest) instead. */
class PortableRemindersTest {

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
                + "&username=test&shopName=FXPortableRem"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        assertEquals(302, post("/setup/import/skip", "_csrf=" + csrf(prompt)).statusCode());
    }

    @Test
    void remindersModuleOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();

            // ---- fixtures through the app surfaces (fresh in-memory
            // shop: the first customer is id 1) ----
            assertEquals(302, post("/customers", "_csrf=" + csrf(get200("/"))
                    + "&customerKind=business&companyName=FXPR Probe Co")
                    .statusCode());
            var vehicle = post("/vehicles", "_csrf=" + csrf(get200("/"))
                    + "&unitNumber=FXPR-V1&vin=FXPRVIN1&make=FxMake"
                    + "&model=FxModel&year=2020&plate=FXPR-1"
                    + "&customerId=1&linkFrom=2026-01-01");
            assertEquals(302, vehicle.statusCode());
            String assetId = vehicle.headers().firstValue("location").orElse("")
                    .replaceAll(".*/vehicles/", "");
            assertTrue(assetId.matches("\\d+"), "vehicle id: " + assetId);
            assertEquals(302, post("/labor/codes", "_csrf=" + csrf(get200("/"))
                    + "&code=FXPRCODE&title=Fx Probe Labor&taxable=on"
                    + "&active=on").statusCode());

            // ---- empty read surfaces render on H2 ----
            assertTrue(get200("/reminders").contains("No reminders")
                    || get200("/reminders").contains("errs-list-body"),
                    "due-reminders grid renders empty");
            assertEquals("[]", get200("/api/v1/reminders/plans"),
                    "fresh shop has no plans");

            // ---- labor generation on H2 (plan insert via generated
            // keys + per-vehicle instances, LAST_INSERT_ID path) ----
            var gen = post("/reminders/labor", "_csrf=" + csrf(get200("/"))
                    + "&laborCodeId=1&customerId=1&days=30&miles=100"
                    + "&run=true");
            assertEquals(302, gen.statusCode());
            String list = get200("/api/v1/reminders");
            assertTrue(list.contains("\"total\":1"), "one instance: " + list);
            assertTrue(list.contains("FXPRCODE Fx Probe Labor"),
                    "plan name binds the labor code: " + list);
            assertTrue(list.contains("\"status\":\"active\""),
                    "instance starts active: " + list);
            assertTrue(list.contains(String.valueOf(
                            LocalDate.now().plusDays(30))),
                    "due date is today+days: " + list);
            assertTrue(list.contains("\"nextDueMileage\":100"),
                    "due mileage is last odometer (0) + miles: " + list);
            Matcher planId = Pattern.compile(
                    "\"planId\"\\s*:\\s*(\\d+)").matcher(list);
            assertTrue(planId.find(), "plan id in list JSON");
            assertTrue(get200("/api/v1/reminders/plans")
                    .contains("\"name\":\"FXPRCODE Fx Probe Labor\""),
                    "plan lists via the API");
            Matcher remId = Pattern.compile(
                    "\"reminderId\"\\s*:\\s*(\\d+)").matcher(list);
            assertTrue(remId.find(), "reminder id in list JSON");
            long reminder = Long.parseLong(remId.group(1));

            // ---- grid reads + shop-scoped filters on H2 ----
            String grid = get200("/reminders");
            assertTrue(grid.contains("FXPRCODE Fx Probe Labor"),
                    "grid shows the generated instance");
            assertTrue(grid.contains("FXPR-V1"),
                    "grid shows the vehicle label");
            assertEquals(1, grid.split("Mark Sent", -1).length - 1,
                    "grid renders exactly the one active row");
            assertTrue(get200("/reminders?status=done").contains("a2k-center"),
                    "done filter renders the empty state");
            assertEquals(400, get("/reminders?status=zzz").statusCode());
            assertTrue(get200("/reminders?f_customer=zzznomatch")
                    .contains("a2k-center"),
                    "negative control renders the empty state");
            assertTrue(get200("/reminders?"
                    + "f_customer=" + java.net.URLEncoder.encode(
                    "FXPR Probe", StandardCharsets.UTF_8))
                    .contains("FXPRCODE Fx Probe Labor"),
                    "customer column filter hits");
            assertEquals(200, get("/reminders?order=due:asc").statusCode());
            assertEquals(200, get("/reminders?order=due:desc").statusCode());
            assertEquals(400, get("/reminders?order=bogus:asc").statusCode());
            assertEquals(400, get("/reminders?f_dueMin=garbage").statusCode());
            assertEquals(400,
                    get("/reminders?f_dueMileageMin=abc").statusCode());

            // ---- detail + mark-sent ladder on H2 (NOW(6) +
            // idempotency + shop scoping) ----
            String detail = get200("/reminders/" + reminder);
            assertTrue(detail.contains("FXPRCODE Fx Probe Labor"),
                    "detail renders the plan");
            assertEquals(302, post("/reminders/" + reminder + "/sent",
                    "_csrf=" + csrf(get200("/"))).statusCode());
            String sent = get200("/api/v1/reminders?status=done");
            assertTrue(sent.contains("\"status\":\"done\""),
                    "sent flips the status: " + sent);
            assertTrue(sent.contains("\"lastNotifiedAt\":")
                    && !sent.contains("\"lastNotifiedAt\":null"),
                    "sent stamps the notification time: " + sent);
            String stamp = sent.replaceAll(
                    ".*\"lastNotifiedAt\":(\"[^\"]*\"|[0-9]+|null).*", "$1");
            assertEquals(302, post("/reminders/" + reminder + "/sent",
                    "_csrf=" + csrf(get200("/"))).statusCode());
            assertEquals(stamp,
                    get200("/api/v1/reminders?status=done").replaceAll(
                            ".*\"lastNotifiedAt\":(\"[^\"]*\"|[0-9]+|null).*",
                            "$1"),
                    "resend is idempotent (stamp unchanged)");
            assertEquals(404, get("/reminders/999999999").statusCode());

            // ---- instance create ladder on H2 (F7/F9 edges) ----
            String search = get200("/reminders/new?q=FXPR");
            assertTrue(search.contains("FXPR Probe Co"),
                    "customer search finds the fixture");
            assertTrue(get200("/reminders/new?q=zzznomatch")
                    .contains("No customers."),
                    "search negative control renders the empty state");
            String stage = get200("/reminders/new?customerId=1");
            assertTrue(stage.contains("FXPR-V1"),
                    "vehicle stage lists the linked vehicle");
            assertTrue(stage.contains("FXPRCODE Fx Probe Labor"),
                    "plan select lists the generated plan");
            var created = post("/reminders", "_csrf=" + csrf(get200("/"))
                    + "&planId=" + planId.group(1) + "&customerId=1"
                    + "&assetId=" + assetId + "&lastServiceAt=2026-12-01"
                    + "&nextDueOn=2026-12-31&nextDueMileage=500");
            assertEquals(302, created.statusCode());
            String createdId = created.headers().firstValue("location")
                    .orElse("").replaceAll(".*/reminders/", "");
            assertTrue(createdId.matches("\\d+"),
                    "create redirects to the detail: " + createdId);
            assertTrue(get200("/reminders/" + createdId)
                    .contains("2026-12-31"),
                    "created instance round-trips the due date");
            assertEquals(2, Integer.parseInt(get200("/api/v1/reminders")
                    .replaceAll(".*\"total\":(\\d+).*", "$1")),
                    "the shop now has two instances");
            assertEquals(400, post("/reminders", "_csrf=" + csrf(get200("/"))
                    + "&customerId=1&assetId=" + assetId).statusCode(),
                    "missing plan is rejected");
            assertEquals(400, post("/reminders", "_csrf=" + csrf(get200("/"))
                    + "&planId=" + planId.group(1) + "&customerId=1"
                    + "&assetId=999999999").statusCode(),
                    "unknown vehicle is rejected");
            assertEquals(400, post("/reminders", "_csrf=" + csrf(get200("/"))
                    + "&planId=" + planId.group(1) + "&customerId=1"
                    + "&assetId=999999999&nextDueOn=garbage").statusCode(),
                    "garbage date is rejected at the edge");

            // ---- labor edges + same-shop plan reuse on H2 ----
            assertEquals(400, post("/reminders/labor",
                    "_csrf=" + csrf(get200("/"))
                    + "&laborCodeId=1&customerId=1").statusCode(),
                    "no days/miles is rejected");
            assertEquals(400, post("/reminders/labor",
                    "_csrf=" + csrf(get200("/"))
                    + "&laborCodeId=999999999&customerId=1&days=30")
                    .statusCode(), "unknown labor code is rejected");
            assertEquals(400, post("/reminders/labor",
                    "_csrf=" + csrf(get200("/"))
                    + "&laborCodeId=1&customerId=1&days=abc")
                    .statusCode(), "garbage days is rejected at the edge");
            assertEquals(302, post("/reminders/labor",
                    "_csrf=" + csrf(get200("/"))
                    + "&laborCodeId=1&customerId=1&days=60&run=false")
                    .statusCode(), "rerun with the same code");
            String plans = get200("/api/v1/reminders/plans");
            assertEquals(1, plans.split("\"planId\"", -1).length - 1,
                    "the rerun reuses the one shop plan");
            assertTrue(plans.contains("\"active\":false"),
                    "Run=No deactivates the plan");
            assertEquals(3, Integer.parseInt(get200("/api/v1/reminders")
                    .replaceAll(".*\"total\":(\\d+).*", "$1")),
                    "the rerun adds its instance");

            // ---- internal notes: empty state on H2 ----
            assertTrue(get200("/reminders/internal").contains("a2k-center"),
                    "internal grid renders the empty state");
            assertEquals("[]", get200("/api/v1/reminders/internal"),
                    "fresh shop has no employee notes");

            // ---- API send family on H2 ----
            var apiSent = postJson("/api/v1/reminders/" + createdId + "/sent", "");
            assertEquals(200, apiSent.statusCode());
            assertTrue(apiSent.body().contains("\"ok\":true"),
                    "API send returns ok: " + apiSent.body());
            assertEquals(404, postJson("/api/v1/reminders/999999999/sent", "")
                    .statusCode());
            assertFalse(get200("/reminders?status=active")
                    .contains("2026-12-31"),
                    "the sent instance leaves the active view");
        }
    }
}
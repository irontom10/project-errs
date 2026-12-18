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

/** QA lane fx-probe-inspections: the inspection module (template
 *  library + recording workflow) on the DEFAULT portable profile
 *  (in-memory H2, --experiment launch, app-POST seeding — the
 *  EngineOnboardingTest helper pattern, same shape as
 *  PortableRemindersTest). Proves the whole CRUD + save ladder on H2:
 *  the idempotent SAFETY seed, template create/edit/update/delete
 *  with the item diff-and-replace path (the +1000000 park on signed
 *  H2 INT), the search with negative controls and the LIKE-escape
 *  probe, the WO and vehicle record workflows with the typed results
 *  (text/number/boolean/choice), the F4/F7/F9 edge contracts, the
 *  delete + item-removal usage guards, and the re-save shape. The
 *  dev-profile twins are InspectionTemplateLibraryTest /
 *  InspectionWorkflowTest / InspectionLegacyMappingTest; the shared
 *  SQL fragments have H2GridSqlCompatTest. */
class PortableInspectionsTest {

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
                + "&username=test&shopName=FXPortableInsp"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        assertEquals(302, post("/setup/import/skip", "_csrf=" + csrf(prompt)).statusCode());
    }

    /** <input value="..."> attribute extraction (QA-2: text-only
     *  stripping reports the inline-edit inputs empty). */
    private static String inputValues(String html, String name) {
        Matcher m = Pattern.compile(
                "name=\"" + name + "\"[^>]*value=\"([^\"]*)\"").matcher(html);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            if (sb.length() > 0)
                sb.append(',');
            sb.append(m.group(1));
        }
        return sb.toString();
    }

    @Test
    void inspectionModuleOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();

            // ---- fixtures through the app surfaces (fresh in-memory
            // shop: the first customer is id 1) ----
            assertEquals(302, post("/customers", "_csrf=" + csrf(get200("/"))
                    + "&customerKind=business&companyName=FXPI Probe Co")
                    .statusCode());
            var vehicle = post("/vehicles", "_csrf=" + csrf(get200("/"))
                    + "&unitNumber=FXPI-V1&vin=FXPIVIN1&make=FxMake"
                    + "&model=FxModel&year=2020&plate=FXPI-1"
                    + "&customerId=1&linkFrom=2026-01-01");
            assertEquals(302, vehicle.statusCode());
            String assetId = vehicle.headers().firstValue("location").orElse("")
                    .replaceAll(".*/vehicles/", "");
            assertTrue(assetId.matches("\\d+"), "vehicle id: " + assetId);

            // ---- SAFETY seed renders + is idempotent on H2 ----
            String library = get200("/workorders/safety-inspection-templates");
            assertTrue(library.contains("Vehicle Safety Inspection"),
                    "the lazily seeded SAFETY template renders");
            assertTrue(library.contains(">25<"),
                    "SAFETY carries the 25 tblWOSafe items: " + library);
            Matcher saf = Pattern.compile(
                    "insp-tpl-code-SAFETY\"\\s+href=\"/workorders/safety-inspection-templates/(\\d+)\"")
                    .matcher(library);
            assertTrue(saf.find(), "SAFETY template id in the library");
            String safetyId = saf.group(1);
            assertTrue(get200("/workorders/safety-inspection-templates")
                    .contains("Vehicle Safety Inspection"),
                    "the seed is idempotent (repeat open, same row set)");

            // ---- library search: hit + negative control + LIKE escape
            // (F8 shape: rows are present, so a garbage bind would
            // surface; the needle binds as String on both profiles) ----
            assertTrue(get200("/workorders/safety-inspection-templates?q=SAFETY")
                    .contains("insp-tpl-code-SAFETY"),
                    "search hits the seeded code");
            assertTrue(get200("/workorders/safety-inspection-templates"
                    + "?q=zzznomatch")
                    .contains("No inspection templates match."),
                    "negative control renders the empty state");
            assertTrue(get200("/workorders/safety-inspection-templates?q=%25")
                    .contains("No inspection templates match."),
                    "escaped LIKE wildcard matches nothing literally");

            // ---- template CRUD round trip on H2 ----
            var created = post("/workorders/safety-inspection-templates",
                    "_csrf=" + csrf(get200("/"))
                    + "&code=FXPI1&name=FXPI round trip"
                    + "&itemCode=A1&itemLabel=Alpha item&itemKind=text&itemUnit=");
            assertEquals(302, created.statusCode());
            String editLoc = created.headers().firstValue("location").orElse("");
            Matcher tm = Pattern.compile(
                    "/workorders/safety-inspection-templates/(\\d+)$").matcher(editLoc);
            assertTrue(tm.find(), "create redirects to the editor: " + editLoc);
            String tpl = tm.group(1);

            String editor = get200("/workorders/safety-inspection-templates/" + tpl);
            assertTrue(editor.contains("Alpha item"),
                    "the editor renders the stored item");
            assertEquals("A1", inputValues(editor, "itemCode"),
                    "item code round-trips through the input value attr");

            // Update: rename + add items + REORDER (exercises the
            // diff-and-replace park offset on signed H2 INT line_number).
            assertEquals(302, post("/workorders/safety-inspection-templates/" + tpl,
                    "_csrf=" + csrf(get200("/"))
                    + "&code=FXPI1&name=FXPI renamed&active=on"
                    + "&itemCode=B1&itemLabel=Bravo item&itemKind=boolean&itemUnit="
                    + "&itemCode=A1&itemLabel=Alpha renamed&itemKind=text&itemUnit=").statusCode());
            String reordered = get200("/workorders/safety-inspection-templates/" + tpl);
            assertEquals("B1,A1", inputValues(reordered, "itemCode"),
                    "the submitted order wins (park + renumber on H2)");
            assertTrue(get200("/workorders/safety-inspection-templates"
                    + "?q=FXPI%20renamed").contains("FXPI renamed"),
                    "the renamed template is findable");

            // ---- WO record workflow on H2 ----
            var wo = post("/workorders", "_csrf=" + csrf(get200("/"))
                    + "&customerId=1&assetId=" + assetId);
            assertEquals(302, wo.statusCode());
            Matcher wm = Pattern.compile("/workorders/(\\d+)$")
                    .matcher(wo.headers().firstValue("location").orElse(""));
            assertTrue(wm.find(), "WO created: " + wm);
            String woId = wm.group(1);

            // Explicit SAFETY selection: the library fixture FXPI1
            // sorts before SAFETY, so the default picker selection
            // would render the fixture's items instead of the legacy
            // surface (default-selection policy is a HANDOFF finding).
            String woForm = get200("/workorders/" + woId
                    + "/safety-inspection?template=" + safetyId);
            assertEquals(25, Pattern.compile("name=\"item\\.[A-Za-z]+\"")
                    .matcher(woForm).results().count(),
                    "the WO form renders the 25 legacy cells");
            assertTrue(woForm.contains("Right Front Tire Tread")
                    && woForm.contains("Carwash"),
                    "the legacy frmWOSafeSub surface renders on H2");
            assertTrue(woForm.contains("No inspections recorded yet."),
                    "fresh WO history renders the empty state");

            var rec = post("/workorders/" + woId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=" + safetyId
                    + "&item.RFTread=12/32&item.RFPSI=80&item.Battery=ok"
                    + "&item.Coolant=%20%20&notes=FXPI WO record");
            assertEquals(302, rec.statusCode(), "record redirects: " + rec.statusCode());
            Matcher sm = Pattern.compile("saved=(\\d+)$")
                    .matcher(rec.headers().firstValue("location").orElse(""));
            assertTrue(sm.find(), "record redirect carries saved=: " + sm);
            String woInsp = sm.group(1);

            String saved = get200("/workorders/" + woId
                    + "/safety-inspection?saved=" + woInsp);
            assertTrue(saved.contains("Recorded inspection"),
                    "the saved detail renders");
            assertTrue(saved.contains("12/32") && saved.contains("80 PSI")
                    && saved.contains(">ok<"),
                    "typed results render (text/number/boolean-ish)");
            // Blank cells stay blank: the detail table carries exactly
            // the three submitted results (2 cells each), never a
            // phantom row for the blank Coolant cell.
            int detailStart = saved.indexOf("insp-detail");
            String detailSection = saved.substring(
                    detailStart, saved.indexOf("</table>", detailStart));
            assertEquals(6, detailSection.split("<td>", -1).length - 1,
                    "only submitted values become result rows");
            assertTrue(saved.contains("FXPI WO record"),
                    "notes round-trip");
            assertTrue(get200("/workorders/" + woId + "/safety-inspection")
                    .contains("FXPI WO record"),
                    "the WO history lists the recorded inspection");

            // re-save: a second save records a NEW inspection (the
            // baseline schema has no per-WO unique key; no 500).
            assertEquals(302, post("/workorders/" + woId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=" + safetyId + "&item.BrkF=ok").statusCode(),
                    "re-save is a fresh record");

            // ---- vehicle record workflow on H2 ----
            assertEquals(302, post("/vehicles/" + assetId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=" + safetyId
                    + "&item.BeltsHoses=12/32&notes=FXPI VEH record").statusCode());
            String vehForm = get200("/vehicles/" + assetId + "/safety-inspection");
            assertTrue(vehForm.contains("FXPI VEH record")
                    && vehForm.contains("FXPI WO record"),
                    "the asset history shows both the vehicle and the WO-tied record");

            // ---- results ladder: boolean checked + choice on H2 ----
            var lad = post("/workorders/safety-inspection-templates",
                    "_csrf=" + csrf(get200("/"))
                    + "&code=FXPI2&name=FXPI ladder"
                    + "&itemCode=BO&itemLabel=Bool item&itemKind=boolean&itemUnit="
                    + "&itemCode=CH&itemLabel=Choice item&itemKind=choice&itemUnit=");
            assertEquals(302, lad.statusCode());
            Matcher lm = Pattern.compile(
                    "/workorders/safety-inspection-templates/(\\d+)$")
                    .matcher(lad.headers().firstValue("location").orElse(""));
            assertTrue(lm.find(), "ladder template: " + lm);
            String ladTpl = lm.group(1);

            var ladRec = post("/vehicles/" + assetId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=" + ladTpl
                    + "&item.BO=on&item.CH=good&notes=FXPI ladder");
            assertEquals(302, ladRec.statusCode(), "ladder record: " + ladRec.statusCode());
            Matcher lsm = Pattern.compile("saved=(\\d+)$")
                    .matcher(ladRec.headers().firstValue("location").orElse(""));
            assertTrue(lsm.find(), "ladder saved=: " + lsm);
            String ladDetail = get200("/vehicles/" + assetId
                    + "/safety-inspection?saved=" + lsm.group(1));
            assertTrue(ladDetail.contains(">yes<") && ladDetail.contains("good"),
                    "boolean renders checked, choice renders its value");

            // ---- usage guards on H2 ----
            assertEquals(409, post("/workorders/safety-inspection-templates/"
                    + ladTpl + "/delete", "_csrf=" + csrf(get200("/")))
                    .statusCode(),
                    "a template with recorded inspections cannot be deleted");
            assertEquals(409, post("/workorders/safety-inspection-templates/"
                    + ladTpl, "_csrf=" + csrf(get200("/"))
                    + "&code=FXPI2&name=FXPI ladder&active=on"
                    + "&itemCode=CH&itemLabel=Choice item&itemKind=choice&itemUnit=")
                    .statusCode(),
                    "an item carrying results cannot be removed");

            // ---- F4/F7/F9 edge contracts on H2 ----
            assertEquals(400, post("/workorders/" + woId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=" + safetyId
                    + "&item.RFPSI=9999999999999999").statusCode(),
                    "number overflow is a 400, never the H2 22001 Invariant");
            assertEquals(400, post("/workorders/" + woId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&item.RFTread=x").statusCode(),
                    "missing template is a 400, never the NOT NULL 500");
            assertEquals(400, post("/workorders/" + woId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=abc").statusCode(),
                    "garbage template is a 400 at the edge");
            assertEquals(404, post("/workorders/" + woId + "/safety-inspection",
                    "_csrf=" + csrf(get200("/"))
                    + "&templateId=999999999").statusCode(),
                    "unknown template is a 404");
            assertEquals(404, get("/workorders/999999999/safety-inspection")
                    .statusCode(), "unknown WO is a 404");
            assertEquals(400, get("/workorders/abc/safety-inspection")
                    .statusCode(), "garbage WO id is a 400");
            assertEquals(404, get("/vehicles/999999999/safety-inspection")
                    .statusCode(), "unknown vehicle is a 404");
            assertEquals(400, post("/workorders/safety-inspection-templates",
                    "_csrf=" + csrf(get200("/"))
                    + "&code=FXPI3&name=" + "N".repeat(201)
                    + "&itemCode=A&itemLabel=a&itemKind=text").statusCode(),
                    "overlong name is a 400 (F4 width cap on H2)");
            // WO without an asset: 400 Validation (asset_id NOT NULL).
            var woNoAsset = post("/workorders", "_csrf=" + csrf(get200("/"))
                    + "&customerId=1");
            assertEquals(302, woNoAsset.statusCode());
            Matcher wnm = Pattern.compile("/workorders/(\\d+)$")
                    .matcher(woNoAsset.headers().firstValue("location").orElse(""));
            assertTrue(wnm.find(), "WO without asset: " + wnm);
            assertEquals(400, post("/workorders/" + wnm.group(1)
                    + "/safety-inspection", "_csrf=" + csrf(get200("/"))
                    + "&templateId=" + safetyId).statusCode(),
                    "WO without an asset is a 400, never the NOT NULL 500");

            // ---- delete of the unused template round-trips ----
            assertEquals(302, post("/workorders/safety-inspection-templates/"
                    + tpl + "/delete", "_csrf=" + csrf(get200("/")))
                    .statusCode(), "unused template deletes");
            assertTrue(get200("/workorders/safety-inspection-templates"
                    + "?q=FXPI1").contains("No inspection templates match."),
                    "the deleted template is gone from the library");
        }
    }
}

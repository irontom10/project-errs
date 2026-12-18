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

/** fx-probe-banking-pages on the DEFAULT portable profile (in-memory
 *  H2 MODE=MySQL, --experiment launch, app-POST seeding — the
 *  EngineOnboardingTest helper pattern): the banking write ladder and
 *  the migration-0022 width caps must hold on H2 exactly as on the
 *  disposable MySQL (the oc-notes lesson: H2 lets what MySQL rejects —
 *  but H2 VARCHAR/CHECK are strict, so the over-width shapes must
 *  still surface as labelled 400s after the fix). The dev-profile twin
 *  is BankingPageProbeTest; the live 36-mapping battery is in
 *  FX-BANKING-PAGES.md. */
class BankingWidthPortableTest {

    private static final String OVER_WIDTH_MONEY =
            "999999999999999999"; // 18 integer digits > DECIMAL(19,2)
    private static final String AT_WIDTH_MONEY =
            "99999999999999999"; // 17 integer digits, exactly at width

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
        base = URI.create("http://127.0.0.1:"
                + context.getWebServer().getPort());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .build();
        return context;
    }

    private HttpResponse<String> send(String path, String type, byte[] body)
            throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null)
            request.header("Content-Type", type)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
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
                + "&username=test&shopName=FXBankW"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get200("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        assertEquals(302, post("/setup/import/skip",
                "_csrf=" + csrf(prompt)).statusCode());
    }

    private static String repeat(char c, int n) {
        return String.valueOf(c).repeat(n);
    }

    /** The bank-account id of the listed row (accounts grid link). */
    private long accountIdOf(String number) throws Exception {
        Matcher match = Pattern.compile(
                "href=\"/accounting/banking/accounts/(\\d+)\"[^>]*>"
                + Pattern.quote(number) + "</a>")
                .matcher(get200("/accounting/banking/accounts"));
        assertTrue(match.find(), "account row renders: " + number);
        return Long.parseLong(match.group(1));
    }

    /** The pay-type id of the listed row (quick-list grid). */
    private long payTypeIdOf(String desc) throws Exception {
        Matcher match = Pattern.compile(
                "class=\"num\">(\\d+)</td>\\s*<td>"
                + Pattern.quote(desc) + "</td>")
                .matcher(get200("/accounting/banking/pay-types/"
                        + "quick-list"));
        assertTrue(match.find(), "pay type row renders: " + desc);
        return Long.parseLong(match.group(1));
    }

    @Test
    void bankingWriteLadderAndWidthCapsOnPortableH2() throws Exception {
        try (var context = launch()) {
            setupAndSkip();
            String csrf = "_csrf="
                    + csrf(get200("/accounting/banking/accounts"));

            // ---- F4 text widths: 51 rejected / 50 persists on H2 ----
            assertEquals(400, post("/accounting/banking/accounts",
                    csrf + "&accountNumber=" + repeat('N', 51)
                    + "&bankName=Width Bank").statusCode());
            assertEquals(400, post("/accounting/banking/accounts",
                    csrf + "&accountNumber=PBPW-2&bankName="
                    + repeat('B', 51)).statusCode());
            assertEquals(302, post("/accounting/banking/accounts",
                    csrf + "&accountNumber=PBPW-AT&bankName=At Width Bank"
                    + "&accountType=PBPW Type").statusCode());
            assertTrue(get200("/accounting/banking/accounts")
                    .contains("PBPW-AT"),
                    "exactly-at-width account persists on H2");
            long account = accountIdOf("PBPW-AT");

            // ---- F4 money widths on the register surface ----
            assertEquals(400, post("/accounting/banking/register/"
                    + "transactions", csrf + "&bankAccountId=" + account
                    + "&transType=Check&payee=PBPW Payee&paymentAmount="
                    + OVER_WIDTH_MONEY).statusCode());
            assertEquals(302, post("/accounting/banking/register/"
                    + "transactions", csrf + "&bankAccountId=" + account
                    + "&transType=Check&payee=PBPW Payee&paymentAmount="
                    + AT_WIDTH_MONEY).statusCode());
            assertTrue(get200("/accounting/banking/register?account="
                    + account).contains(AT_WIDTH_MONEY),
                    "at-width check persists on H2");

            // ---- drawer day widths (H2 DECIMAL strict) ----
            assertEquals(400, post("/accounting/banking/drawer/day",
                    csrf + "&cashDate=2026-12-20&beginningBalance="
                    + OVER_WIDTH_MONEY).statusCode());
            assertEquals(302, post("/accounting/banking/drawer/day",
                    csrf + "&cashDate=2026-12-20&beginningBalance="
                    + AT_WIDTH_MONEY).statusCode());
            assertTrue(get200("/accounting/banking/drawer?date=2026-12-20")
                    .contains(AT_WIDTH_MONEY),
                    "at-width drawer day persists on H2");

            // ---- deposit needs a receipt; the fresh shop has none ----
            assertEquals(400, post("/accounting/banking/deposit",
                    csrf + "&bankAccountId=" + account).statusCode());

            // ---- the rest of the write ladder on H2 ----
            assertEquals(302, post("/accounting/banking/accounts/types",
                    csrf + "&typeName=PBPW Type2").statusCode());
            String stub = get200("/accounting/banking/register?account="
                    + account);
            Matcher trans = Pattern.compile(
                    "transactions/(\\d+)/stub").matcher(stub);
            assertTrue(trans.find(), "register renders the stub link");
            assertEquals(302, post("/accounting/banking/register/"
                    + "transactions/" + trans.group(1) + "/stub",
                    csrf + "&line1=PBPW stub line").statusCode());
            assertTrue(get200("/accounting/banking/register/transactions/"
                    + trans.group(1) + "/stub")
                    .contains("PBPW stub line"),
                    "stub round-trips on H2");
            assertTrue(get200("/accounting/banking/register/print?account="
                    + account + "&mode=register").contains("PBPW Payee"),
                    "register print renders on H2");
            assertTrue(get200("/accounting/banking/print/accounts"
                    + "?mode=all").contains("PBPW-AT"),
                    "print accounts renders on H2");
            assertEquals(404, get("/accounting/banking/print/check/"
                    + 999999).statusCode());
            assertEquals(404, get("/accounting/banking/deposit/"
                    + 999999).statusCode());
            assertEquals(302, post("/accounting/banking/drawer/"
                    + "use-cash-draw",
                    csrf + "&useCashDraw=No").statusCode());
            assertTrue(get200("/accounting/banking/drawer")
                    .contains("set to No"),
                    "use-cash-draw gate toggles on H2");
            assertEquals(302, post("/accounting/banking/pay-types",
                    csrf + "&payDesc=PBPW Regular").statusCode());
            assertEquals(302, post("/accounting/banking/pay-types/"
                    + payTypeIdOf("PBPW Regular"),
                    csrf + "&payDesc=PBPW Renamed").statusCode());
            assertTrue(get200("/accounting/banking/pay-types/quick-list")
                    .contains("PBPW Renamed")
                    || get200("/accounting/banking/pay-types")
                            .contains("PBPW Renamed"),
                    "pay type update round-trips on H2");
            assertEquals(302, post("/accounting/banking/prefs",
                    csrf + "&companyName=PBPW Letterhead"
                    + "&defaultBankAccountNumber=PBPW-AT").statusCode());
            assertTrue(get200("/accounting/banking/register")
                    .contains("PBPW Letterhead"),
                    "writer prefs render on H2");
        }
    }
}
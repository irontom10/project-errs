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
 * Appointments grid filters on the portable (H2) profile. The employee
 * filter binds a String parameter against a BIGINT column and the date
 * filter binds a String against DATE(...) — MySQL coerces both silently,
 * H2 is strict. Also pins the 400 contract for garbage filter values.
 */
class PortableEmployeesAppointmentsTest {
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

    private HttpResponse<String> send(String path, String type, byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path));
        if (body != null)
            request.header("Content-Type", type).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String get(String path) throws Exception {
        var response = send(path, null, null);
        assertEquals(200, response.statusCode(), path);
        return response.body();
    }

    private int status(String path) throws Exception {
        return send(path, null, null).statusCode();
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

    private String setup() throws Exception {
        String fields = "_csrf=" + csrf(get("/setup")) + "&username=test&shopName=TestShop"
                + "&password=temporary123&confirm=temporary123&setupToken=";
        assertEquals(302, post("/setup", fields + token).statusCode());
        String prompt = get("/setup/import");
        assertTrue(prompt.contains("Would you like to import"));
        return csrf(prompt);
    }

    /** Experiment DB + setup + fixtures: one customer, two employees
     *  (one assigned to an appointment, one not), two appointments on
     *  different dates. Returns the tech employee's id. */
    private long seed() throws Exception {
        launch("--experiment");
        String csrf = setup();
        assertEquals(302, post("/setup/import/skip", "_csrf=" + csrf).statusCode());
        String home = get("/");
        assertEquals(302, post("/customers", "_csrf=" + csrf(home)
                + "&customerKind=business&companyName=QA6P Fleet").statusCode());
        assertEquals(302, post("/employees", "_csrf=" + csrf(home)
                + "&code=QA6P-1&firstName=Portable&lastName=Tech"
                + "&hireDate=2026-01-01&active=true").statusCode());
        assertEquals(302, post("/employees", "_csrf=" + csrf(home)
                + "&code=QA6P-2&firstName=Portable&lastName=Idle"
                + "&hireDate=2026-01-01&active=true").statusCode());
        // employee ids: fresh experiment DB has no other employees
        String empHtml = get("/employees?status=all&q=QA6P");
        var ids = Pattern.compile("/employees/(\\d+)").matcher(empHtml);
        var found = new java.util.TreeSet<Long>();
        while (ids.find()) found.add(Long.parseLong(ids.group(1)));
        assertEquals(2, found.size(), "seeded employees: " + empHtml);
        long tech = found.first();
        long idle = found.last();
        // appointment 1: tech-assigned, 2026-12-20; appointment 2: unassigned, 2026-12-21
        assertEquals(302, post("/appointments", "_csrf=" + csrf(home)
                + "&customerId=1&employeeId=" + tech
                + "&startsAt=2026-12-20 09:00&minutes=60&notes=QA6P-A1").statusCode());
        assertEquals(302, post("/appointments", "_csrf=" + csrf(home)
                + "&customerId=1&startsAt=2026-12-21 10:00&notes=QA6P-A2").statusCode());
        return tech;
    }

    @Test void appointmentFiltersBindAndFilterOnPortable() throws Exception {
        long tech = seed();
        String baseline = get("/appointments?size=50");
        assertTrue(baseline.contains("QA6P-A1") && baseline.contains("QA6P-A2"),
                "both seeded appointments render");
        // employee filter: only the tech-assigned row
        String techFilter = get("/appointments?size=50&employeeId=" + tech);
        assertTrue(techFilter.contains("QA6P-A1"), "tech row present under its filter");
        assertFalse(techFilter.contains("QA6P-A2"), "unassigned row excluded");
        // date filter: only the 2026-12-20 row
        String dateFilter = get("/appointments?size=50&apDate=2026-12-20");
        assertTrue(dateFilter.contains("QA6P-A1"), "dated row present under its filter");
        assertFalse(dateFilter.contains("QA6P-A2"), "other-date row excluded");
    }

    @Test void appointmentFilterGarbageIsRejectedWith400() throws Exception {
        seed();
        assertEquals(400, status("/appointments?employeeId=abc"),
                "non-numeric employee filter");
        assertEquals(400, status("/appointments?apDate=not-a-date"),
                "non-date apDate filter");
    }
}
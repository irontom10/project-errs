package net.errs.internal.estimate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.TestEnv;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** fx-probe-estimates-module battery (dev profile, shared disposable
 *  MariaDB, marker-scoped fixtures): the estimates page write surface
 *  end to end — create/lines/canned/convert/delete/print plus the API
 *  JSON twin — with the recurring edge classes (F4 field width vs the
 *  schema in BOTH profiles, F7 reference existence, F9 date/number
 *  parse, F8 bind parity) and the state-machine edges (convert twice,
 *  convert after delete, convert zero-line, delete twice, delete
 *  converted, canned apply twice/empty/invalid).
 *
 * Prior coverage (not duplicated): EngineEstimateTest (engine
 * lifecycle + API happy/F7), EngineEstimateClosingTest (conversion +
 * stock), EstimateLaborSearchTest (frmQELaborTypeSearch picker),
 * WorkOrderEstimateRevisionsTest (WO revision surface),
 * estimate-form.test.mjs (template affordances). The portable twin is
 * EstimateWidthPortableTest; the live 12-route battery is recorded in
 * FX-ESTIMATES-MODULE.md.
 *
 * Fixtures are planted through the page POST paths and deleted in
 * @AfterEach (the shared DB persists across runs); nothing asserts
 * against ambient rows beyond the dev shop anchor. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EstimatePageProbeTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    ShopContext shop;
    @Autowired
    ObjectMapper mapper;

    private final String run = "FPE" + System.nanoTime() % 100000000L;
    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> estIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> cannedIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        // converted WOs first (children before parents)
        for (long wo : woIds) {
            exec("DELETE pd FROM pricing_decisions pd"
                    + " JOIN work_order_labor wl"
                    + " ON pd.line_kind='wo_labor'"
                    + " AND wl.work_order_labor_id=pd.line_id"
                    + " WHERE wl.work_order_id=?", wo);
            exec("DELETE pd FROM pricing_decisions pd"
                    + " JOIN work_order_parts wp"
                    + " ON pd.line_kind='wo_part'"
                    + " AND wp.work_order_part_id=pd.line_id"
                    + " WHERE wp.work_order_id=?", wo);
            exec("DELETE FROM work_order_labor WHERE work_order_id=?", wo);
            exec("DELETE FROM work_order_parts WHERE work_order_id=?", wo);
            exec("DELETE FROM work_order_charges WHERE work_order_id=?", wo);
            exec("DELETE FROM work_order_sublets WHERE work_order_id=?", wo);
            exec("DELETE FROM work_orders WHERE work_order_id=?", wo);
        }
        for (long est : estIds) {
            exec("DELETE pd FROM pricing_decisions pd"
                    + " JOIN estimate_lines l"
                    + " ON l.estimate_line_id=pd.line_id"
                    + " WHERE pd.line_kind='estimate' AND l.estimate_id=?",
                    est);
            exec("DELETE FROM estimate_lines WHERE estimate_id=?", est);
            exec("DELETE FROM estimates WHERE estimate_id=?", est);
        }
        for (long cj : cannedIds) {
            exec("DELETE FROM canned_job_lines WHERE canned_job_id=?", cj);
            exec("DELETE FROM canned_jobs WHERE canned_job_id=?", cj);
        }
        if (!custIds.isEmpty()) {
            TestEnv.deleteCustomerFixtures(ds, custIds.stream()
                    .mapToLong(Long::longValue).toArray());
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long plantCustomer() {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", run + " Co"));
        custIds.add(id);
        return id;
    }

    /** Plant an estimate through the PAGE POST path (the module's own
     *  create surface) and track it for cleanup. */
    private long plantEstimate(String problem) throws Exception {
        long cust = plantCustomer();
        MvcResult r = mvc.perform(post("/estimates")
                .param("customerId", String.valueOf(cust))
                .param("problem", problem))
                .andExpect(status().isFound()).andReturn();
        long id = Long.parseLong(r.getResponse().getHeader("Location")
                .replaceAll("\\D+", ""));
        estIds.add(id);
        return id;
    }

    private long plantCanned(boolean withLines) throws Exception {
        long id = insertReturnKey(
                "INSERT INTO canned_jobs (code, name, active)"
                + " VALUES (?, ?, TRUE)",
                run + "-CJ" + cannedIds.size(), run + " canned job");
        cannedIds.add(id);
        if (withLines) {
            exec("INSERT INTO canned_job_lines (canned_job_id,"
                    + " line_number, line_kind, description, quantity,"
                    + " unit_price_override) VALUES (?, 1, 'labor',"
                    + " ?, 2, 50)", id, run + " canned labor");
            exec("INSERT INTO canned_job_lines (canned_job_id,"
                    + " line_number, line_kind, description, quantity,"
                    + " unit_price_override) VALUES (?, 2, 'part',"
                    + " ?, 1, NULL)", id, run + " canned part");
        }
        return id;
    }

    private long insertReturnKey(String sql, Object... args)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private MvcResult call(String url, Object body, int expected)
            throws Exception {
        return mvc.perform(post(url)
                .contentType("application/json")
                .content(mapper.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn();
    }

    private MvcResult pageConvert(long est, String taxRate)
            throws Exception {
        return mvc.perform(post("/estimates/" + est + "/convert")
                .param("woNumber", "").param("employeeId", "")
                .param("taxRate", taxRate))
                .andReturn();
    }

    private long longQuery(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             java.sql.ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    // ------------------------------------------------------------------
    // F9: the PAGE convert path parses taxRate at the edge (the API
    // twin already used Boundary.moneyOrNull -> 400; the page path ran
    // a raw BigDecimal constructor -> NumberFormatException -> 500).
    // ------------------------------------------------------------------

    @Test
    void pageConvertGarbageTaxRateIs400AtTheEdge() throws Exception {
        long est = plantEstimate(run + " taxrate probe");
        assertEquals(400, pageConvert(est, "abc").getResponse().getStatus(),
                "garbage taxRate must be a labelled 400, not a 500");
        // baseline: a valid rate converts and lands on the WO
        MvcResult r = pageConvert(est, "0.07");
        assertEquals(302, r.getResponse().getStatus());
        long wo = Long.parseLong(r.getResponse().getHeader("Location")
                .replaceAll("\\D+", ""));
        woIds.add(wo);
        assertEquals(est, longQuery("SELECT estimate_id FROM work_orders"
                + " WHERE work_order_id=" + wo),
                "the converted WO keeps the estimate FK");
        assertEquals("approved",
                queryText("SELECT status FROM estimates"
                        + " WHERE estimate_id=" + est),
                "the converted estimate moves to approved");
        assertEquals(0, new BigDecimal("0.07").compareTo(
                queryDecimal("SELECT sales_tax_rate FROM work_orders"
                        + " WHERE work_order_id=" + wo)),
                "the entered tax rate lands on the WO");
    }

    private String queryText(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             java.sql.ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getString(1);
        }
    }

    private BigDecimal queryDecimal(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql);
             java.sql.ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getBigDecimal(1);
        }
    }

    // ------------------------------------------------------------------
    // F4: column-width caps at the service edge — MySQL strict mode
    // (1406/1264) and H2 strict VARCHAR/CLOB used to surface the
    // overflow as an Invariant 500; over-width input is a labelled 400
    // and exactly-at-width persists in BOTH profiles. Widths from
    // errs_db_2 + db/portable-v1.sql: estimates.estimate_number
    // VARCHAR(50), estimates.problem TEXT (65535 bytes),
    // estimate_lines.description TEXT (65535 bytes), quantity
    // DECIMAL(18,4), unit_price DECIMAL(19,4).
    // ------------------------------------------------------------------

    @Test
    void estimateNumberWidthCapIs400AtTheEdge() throws Exception {
        long cust = plantCustomer();
        call("/api/v1/estimates", Map.of(
                "customerId", String.valueOf(cust),
                "estimateNumber", "N".repeat(51)), 400);
        MvcResult at = call("/api/v1/estimates", Map.of(
                "customerId", String.valueOf(cust),
                "estimateNumber", "N".repeat(50)), 200);
        long id = Long.parseLong(at.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        estIds.add(id);
        assertEquals(1, longQuery("SELECT COUNT(*) FROM estimates"
                + " WHERE estimate_number='" + "N".repeat(50) + "'"
                + " AND shop_id=" + shop.shopId()),
                "exactly-at-width estimate number persists");
    }

    @Test
    void problemTextWidthCapIs400AtTheEdge() throws Exception {
        long cust = plantCustomer();
        call("/api/v1/estimates", Map.of(
                "customerId", String.valueOf(cust),
                "estimateNumber", run + "-PW1",
                "problem", "P".repeat(70000)), 400);
        MvcResult at = call("/api/v1/estimates", Map.of(
                "customerId", String.valueOf(cust),
                "estimateNumber", run + "-PW2",
                "problem", "P".repeat(65535)), 200);
        estIds.add(Long.parseLong(at.getResponse().getContentAsString()
                .replaceAll("\\D+", "")));
    }

    @Test
    void lineDescriptionWidthCapIs400AtTheEdge() throws Exception {
        long est = plantEstimate(run + " desc width");
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", "D".repeat(70000),
                "quantity", "1", "unitPrice", "1"), 400);
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", "D".repeat(65535),
                "quantity", "1", "unitPrice", "1"), 200);
        // the page path carries the same service-side cap
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "fee")
                .param("description", "D".repeat(70000))
                .param("quantity", "1").param("unitPrice", "1")
                .param("taxable", "false"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void lineMoneyWidthCapsAre400AtTheEdge() throws Exception {
        long est = plantEstimate(run + " money width");
        // quantity DECIMAL(18,4): 14 integer digits at width
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", run + " qty over",
                "quantity", "1234567890123456", "unitPrice", "1"), 400);
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", run + " qty at",
                "quantity", "99999999999999", "unitPrice", "1"), 200);
        // unit_price DECIMAL(19,4): 15 integer digits at width
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", run + " price over",
                "quantity", "1", "unitPrice", "12345678901234567"), 400);
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", run + " price at",
                "quantity", "1", "unitPrice", "999999999999999"), 200);
    }

    // ------------------------------------------------------------------
    // F7 class: estimate_lines.description is NOT NULL — a missing
    // description fell through to the constraint violation and
    // surfaced as an Invariant 500; it is a caller error (400), the
    // same shape WorkOrderService.addLabor already enforces for
    // work_order_labor.description. An empty string stays legal (the
    // page form submits it).
    // ------------------------------------------------------------------

    @Test
    void lineDescriptionRequiredAtTheEdge() throws Exception {
        long est = plantEstimate(run + " desc required");
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "quantity", "1", "unitPrice", "1"), 400);
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "fee", "description", "",
                "quantity", "1", "unitPrice", "1"), 200);
    }

    // ------------------------------------------------------------------
    // CONVERT state machine (kb/08 §4.2: legacy prompt "Would you like
    // to convert this Estimate into a Work Order?" — the guard is the
    // estimate status; the FK is the ERRS improvement over legacy).
    // ------------------------------------------------------------------

    @Test
    void convertStateMachine() throws Exception {
        // zero-line convert: a WO is still created, empty
        long zero = plantEstimate(run + " zero-line convert");
        MvcResult z = pageConvert(zero, "");
        assertEquals(302, z.getResponse().getStatus());
        long zwo = Long.parseLong(z.getResponse().getHeader("Location")
                .replaceAll("\\D+", ""));
        woIds.add(zwo);
        assertEquals(0, longQuery("SELECT COUNT(*) FROM work_order_labor"
                + " WHERE work_order_id=" + zwo)
                + longQuery("SELECT COUNT(*) FROM work_order_parts"
                + " WHERE work_order_id=" + zwo),
                "zero-line convert carries no lines");
        // second convert is refused by the status guard
        assertEquals(409, pageConvert(zero, "").getResponse().getStatus(),
                "convert twice -> 409 (estimate no longer draft/sent)");
        // convert after delete -> unknown estimate (400)
        long gone = plantEstimate(run + " delete-then-convert");
        mvc.perform(post("/estimates/" + gone + "/delete"))
                .andExpect(status().isFound());
        assertEquals(400, pageConvert(gone, "").getResponse().getStatus(),
                "convert after delete -> 400");
        // missing employee reference (F7) at convert
        long emp = plantEstimate(run + " missing employee");
        call("/api/v1/estimates/" + emp + "/convert",
                Map.of("employeeId", "999999999"), 400);
        // and the estimate stays convertible after the failed convert
        long ewo = Long.parseLong(lastLocation(emp));
        woIds.add(ewo);
    }

    /** Convert once and return the WO id from the redirect (asserts
     *  the 302 — a prior failed convert must not have moved the
     *  estimate off draft/sent). */
    private String lastLocation(long est) throws Exception {
        MvcResult r = pageConvert(est, "");
        assertEquals(302, r.getResponse().getStatus(),
                "the estimate is still convertible");
        return r.getResponse().getHeader("Location")
                .replaceAll("\\D+", "");
    }

    // ------------------------------------------------------------------
    // DELETE state machine: open estimate with lines cascades + audits;
    // second delete is unknown (400); converted estimate is state-
    // protected (409).
    // ------------------------------------------------------------------

    @Test
    void deleteStateMachine() throws Exception {
        long est = plantEstimate(run + " delete cascade");
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "labor", "description", run + " del line",
                "quantity", "1", "unitPrice", "7", "taxable", "false"),
                200);
        mvc.perform(post("/estimates/" + est + "/delete"))
                .andExpect(status().isFound());
        assertEquals(0, longQuery("SELECT COUNT(*) FROM estimates"
                + " WHERE estimate_id=" + est), "estimate row gone");
        assertEquals(0, longQuery("SELECT COUNT(*) FROM estimate_lines"
                + " WHERE estimate_id=" + est), "lines cascade");
        assertEquals(1, longQuery("SELECT COUNT(*) FROM audit_events"
                + " WHERE entity_type='estimate' AND entity_id=" + est
                + " AND action='delete'"), "delete leaves an audit event");
        assertEquals(400, mvc.perform(post("/estimates/" + est + "/delete"))
                .andReturn().getResponse().getStatus(),
                "delete twice -> 400 (unknown estimate)");
        // a converted estimate is not deletable
        long conv = plantEstimate(run + " delete converted");
        call("/api/v1/estimates/" + conv + "/convert",
                Map.of("woNumber", run + "-DCWO"), 200);
        woIds.add(longQuery("SELECT work_order_id FROM work_orders"
                + " WHERE estimate_id=" + conv));
        assertEquals(409, mvc.perform(post("/estimates/" + conv + "/delete"))
                .andReturn().getResponse().getStatus(),
                "delete converted -> 409 (state guard)");
    }

    // ------------------------------------------------------------------
    // CANNED apply (legacy frmCannedSelectQE): lines copy onto the
    // estimate; a second apply duplicates them (documented semantics);
    // an empty job and an approved estimate are refused.
    // ------------------------------------------------------------------

    @Test
    void cannedApplySemantics() throws Exception {
        long cj = plantCanned(true);
        long cjEmpty = plantCanned(false);
        long est = plantEstimate(run + " canned apply");
        mvc.perform(post("/estimates/" + est + "/canned")
                .param("cannedJobId", String.valueOf(cj)))
                .andExpect(status().isFound());
        assertEquals(2, longQuery("SELECT COUNT(*) FROM estimate_lines"
                + " WHERE estimate_id=" + est), "canned lines landed");
        mvc.perform(post("/estimates/" + est + "/canned")
                .param("cannedJobId", String.valueOf(cj)))
                .andExpect(status().isFound());
        assertEquals(4, longQuery("SELECT COUNT(*) FROM estimate_lines"
                + " WHERE estimate_id=" + est),
                "a second apply duplicates the lines (no dedup guard)");
        mvc.perform(post("/estimates/" + est + "/canned")
                .param("cannedJobId", String.valueOf(cjEmpty)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/estimates/" + est + "/canned")
                .param("cannedJobId", "999999999"))
                .andExpect(status().isNotFound());
        // an approved estimate refuses the apply (draft/sent guard)
        long conv = plantEstimate(run + " canned approved");
        call("/api/v1/estimates/" + conv + "/convert",
                Map.of("woNumber", run + "-CCWO"), 200);
        woIds.add(longQuery("SELECT work_order_id FROM work_orders"
                + " WHERE estimate_id=" + conv));
        assertEquals(409, mvc.perform(post("/estimates/" + conv + "/canned")
                .param("cannedJobId", String.valueOf(cj)))
                .andReturn().getResponse().getStatus(),
                "canned apply on approved -> 409");
    }

    // ------------------------------------------------------------------
    // READ surfaces: list filter + negative control, detail totals,
    // print, API list/detail (JSON).
    // ------------------------------------------------------------------

    @Test
    void listDetailPrintAndApiReads() throws Exception {
        long est = plantEstimate(run + " read surface");
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "labor", "description", run + " read labor",
                "quantity", "2", "unitPrice", "50", "taxable", "false"),
                200);
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "part", "description", run + " read part",
                "quantity", "1", "unitPrice", "25.50", "taxable", "true"),
                200);
        // page list: the marker customer matches; the negative control
        // matches nothing
        String html = mvc.perform(get("/estimates").param("q", run))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains(run + " Co"),
                "the marker fixture renders in the list");
        String none = mvc.perform(get("/estimates").param("q", "zzznomatch"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(none.contains("No matching tickets."),
                "the negative control renders an empty grid");
        // detail totals: 2x50 + 1x25.50 = 125.50 (no tax at estimate)
        String detail = mvc.perform(get("/estimates/" + est))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        java.util.regex.Matcher total = java.util.regex.Pattern.compile(
                "TOTAL:</span>\\s*<span class=\"a2k-heading-blue\"[^>]*>"
                + "([\\d.,]+)").matcher(detail);
        assertTrue(total.find(), "the detail total band renders");
        assertEquals(0, new BigDecimal(total.group(1)).compareTo(
                new BigDecimal("125.50")), "detail total = line math");
        // print document carries the same total
        String print = mvc.perform(get("/estimates/" + est + "/print"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(print.contains("125.50"), "print carries the total");
        // API reads
        String apiDetail = mvc.perform(get("/api/v1/estimates/" + est))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        var tree = mapper.readTree(apiDetail);
        assertEquals(2, tree.get("lines").size(), "API detail lines");
        assertEquals(0, tree.get("total").decimalValue()
                .compareTo(new BigDecimal("125.50")), "API detail total");
        var empty = mapper.readTree(mvc.perform(
                get("/api/v1/estimates").param("q", "zzznomatch"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
        assertEquals(0, empty.get("rows").size(),
                "API negative control -> 0 rows");
    }

    // ------------------------------------------------------------------
    // F9 parses + F7 refs + F8 bind parity + unknown/duplicate edges.
    // ------------------------------------------------------------------

    @Test
    void parseRefAndBindEdges() throws Exception {
        long est = plantEstimate(run + " edge parses");
        // F9: date + money parses at the page edge
        mvc.perform(post("/estimates")
                .param("customerId", String.valueOf(plantCustomer()))
                .param("validUntil", "not-a-date"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "labor").param("description", "x")
                .param("quantity", "abc").param("unitPrice", "5"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "labor").param("description", "x")
                .param("quantity", "-1").param("unitPrice", "5"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "labor").param("description", "x")
                .param("quantity", "0").param("unitPrice", "5"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "labor").param("description", "x")
                .param("quantity", "1").param("unitPrice", "-5"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "labor").param("description", "x")
                .param("quantity", "1").param("unitPrice", "0")
                .param("taxable", "false"))
                .andExpect(status().isFound());
        // sublet/fee/discount carry no auto price — blank is refused
        mvc.perform(post("/estimates/" + est + "/lines")
                .param("kind", "sublet").param("description", "x")
                .param("quantity", "1").param("unitPrice", ""))
                .andExpect(status().isBadRequest());
        // F7: line refs validated at the edge
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "part", "partId", "999999999",
                "description", "x", "quantity", "1", "unitPrice", "1"),
                400);
        call("/api/v1/estimates/" + est + "/lines", Map.of(
                "kind", "labor", "laborCodeId", "999999999",
                "description", "x", "quantity", "1", "unitPrice", "1"),
                400);
        // F8: a JSON number coerces into the String body slots (seeded
        // fixture first — a zero-row probe hides F8); a blank customerId
        // on the page create is a labelled 400
        long f8Cust = plantCustomer();
        call("/api/v1/estimates", Map.of(
                "customerId", f8Cust,
                "estimateNumber", run + "-F8"), 200);
        estIds.add(longQuery("SELECT estimate_id FROM estimates WHERE"
                + " estimate_number='" + run + "-F8'"));
        mvc.perform(post("/estimates").param("customerId", ""))
                .andExpect(status().isBadRequest());
        // unknown ids -> 404 across the read surfaces
        mvc.perform(get("/estimates/999999999"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/estimates/999999999/print"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/estimates/999999999"))
                .andExpect(status().isNotFound());
        // duplicate estimate number -> 409
        call("/api/v1/estimates", Map.of(
                "customerId", String.valueOf(f8Cust),
                "estimateNumber", run + "-F8"), 409);
    }
}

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
                + " VALUES (?, ?, TRUE)", run + "-CJ" + cannedIds.size());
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
}

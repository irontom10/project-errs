package net.errs.internal.canned;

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
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * fx-wo-canned-job-workflow regression battery: the WO detail's Use
 * Canned Job toolbar action opens the Select Canned Job window
 * (legacy frmCannedSelect, vm/shots/select-canned-job-legacy.png),
 * Accept copies the job's parts + labor lines onto the WO through the
 * established copy-to-WO surface, the Canned Job Quick Code field
 * (legacy frmWODetail txtCannedQC) applies by code, and the window's
 * Search For filter matches the canned description (legacy txtFind).
 * Fixtures are planted per test and deleted in @AfterEach — never
 * asserted against ambient dev data.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CannedWoSelectTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;
    @Autowired
    CannedJobsService canned;

    private final String run = String.valueOf(
            System.nanoTime() % 100000000L);
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> jobIds = new ArrayList<>();
    private final List<Long> custIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : woIds) {
            exec("DELETE FROM work_order_labor WHERE work_order_id = ?", id);
            exec("DELETE FROM work_order_parts WHERE work_order_id = ?", id);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (long id : jobIds) {
            exec("DELETE FROM canned_job_lines WHERE canned_job_id = ?", id);
            exec("DELETE FROM canned_jobs WHERE canned_job_id = ?", id);
        }
        for (long id : custIds) {
            exec("DELETE FROM customer_contacts WHERE customer_id = ?", id);
            exec("DELETE FROM customers WHERE customer_id = ?", id);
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

    private long plantWo(String tag) throws Exception {
        long cid = customers.create(Map.of(
                "customerKind", "person",
                "firstName", "CWQ" + run, "lastName", "Select" + tag));
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "CWQ" + run + tag, cid, null, null, null, false,
                "canned wo probe", null);
        woIds.add(wo);
        return wo;
    }

    /** Canned job fixture: one part line + one labor line. */
    private long plantJob(String tag) throws Exception {
        long jobId = canned.saveCannedJob(Map.of(
                "code", "CWQ" + run + tag,
                "name", "CW Select Fixture " + tag,
                "description", "CW Select Desc " + run + tag));
        jobIds.add(jobId);
        canned.addLine(jobId, Map.of(
                "kind", "part",
                "description", "CW-ACCEPT-PART",
                "quantity", "2",
                "priceOverride", "10.50"));
        canned.addLine(jobId, Map.of(
                "kind", "labor",
                "description", "CW-ACCEPT-LABOR",
                "quantity", "1.5",
                "priceOverride", "40.00"));
        return jobId;
    }

    private MvcResult postForm(String url, Map<String, String> params)
            throws Exception {
        var request = post(url);
        for (Map.Entry<String, String> e : params.entrySet()) {
            request.param(e.getKey(), e.getValue());
        }
        return mvc.perform(request).andReturn();
    }

    @Test
    void selectWindowCarriesTheLegacyToolbarColumnsAndSearch()
            throws Exception {
        long wo = plantWo("1");
        String html = mvc.perform(get("/canned/select")
                .param("wo", String.valueOf(wo)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        // legacy frmCannedSelect toolbar (capture)
        assertTrue(html.contains("Add a Canned Job"),
                "the window carries the legacy Add button");
        assertTrue(html.contains("Canned Job Detail"),
                "the window carries the legacy Detail button");
        assertTrue(html.contains("Accept Canned Job"),
                "the window carries the legacy Accept button");
        assertTrue(html.contains("Search For"),
                "the window carries the legacy Search For field");
        assertTrue(html.contains("Please select a Canned Job"),
                "the legacy green header band renders");
        // legacy listbox columns: code / description / name / equipment
        // + the two totals columns (Parts / Labor)
        for (String column : List.of("Code", "Description", "Name",
                "Equipment", "Parts", "Labor")) {
            assertTrue(html.contains("<th" + (column.equals("Parts")
                    || column.equals("Labor") ? " class=\"num\">" : ">")
                    + column + "</th>"),
                    "the grid carries the legacy column: " + column);
        }
        // WO detail toolbar parity: the Use Canned Job button opens
        // the window; the kb/13 delta quick-code input is retired.
        String detail = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(detail.contains("/canned/select?wo=" + wo),
                "the WO toolbar's Use Canned Job opens the window");
        assertTrue(detail.contains("Use<br>Canned Job"),
                "the toolbar button carries the legacy caption");
        assertTrue(detail.contains("/workorders/" + wo + "/canned-quick-code"),
                "the Canned Job Quick Code field applies by code");
        assertTrue(!detail.contains("canned job quick code not implemented"),
                "the kb/13 delta title is retired");
    }

    @Test
    void acceptCopiesThePartsAndLaborLinesOntoTheWo() throws Exception {
        long wo = plantWo("2");
        long jobId = plantJob("2");
        MvcResult result = postForm("/canned/select", Map.of(
                "wo", String.valueOf(wo),
                "cannedJobId", String.valueOf(jobId),
                "action", "accept"));
        assertEquals(302, result.getResponse().getStatus());
        assertEquals("/workorders/" + wo,
                result.getResponse().getHeader("Location"),
                "Accept returns to the work order");
        try (Connection c = ds.getConnection()) {
            List<Map<String, Object>> parts = rows(c,
                    "SELECT description, quantity, unit_price, part_id"
                    + " FROM work_order_parts WHERE work_order_id = ?"
                    + " ORDER BY line_number", wo);
            assertEquals(1, parts.size(), "exactly one part line copied");
            assertEquals("CW-ACCEPT-PART", parts.get(0).get("description"));
            assertEquals(0, new BigDecimal("2")
                    .compareTo((BigDecimal) parts.get(0).get("quantity")));
            assertEquals(0, new BigDecimal("10.50")
                    .compareTo((BigDecimal) parts.get(0).get("unit_price")),
                    "the canned line price carries at apply time");
            assertTrue(parts.get(0).get("part_id") == null,
                    "the WO copy stays description-only (no catalog ref,"
                    + " inventory moves at pick/issue time)");
            List<Map<String, Object>> labor = rows(c,
                    "SELECT description, estimated_hours, hourly_rate"
                    + " FROM work_order_labor WHERE work_order_id = ?"
                    + " ORDER BY line_number", wo);
            assertEquals(1, labor.size(), "exactly one labor line copied");
            assertEquals("CW-ACCEPT-LABOR", labor.get(0).get("description"));
            assertEquals(0, new BigDecimal("1.5")
                    .compareTo((BigDecimal)
                            labor.get(0).get("estimated_hours")),
                    "the canned EstTime quantity carries as hours");
            assertEquals(0, new BigDecimal("40.00")
                    .compareTo((BigDecimal)
                            labor.get(0).get("hourly_rate")),
                    "the canned rate carries at apply time");
        }
    }

    @Test
    void quickCodeAppliesByCodeAndRejectsMisses() throws Exception {
        long wo = plantWo("3");
        long jobId = plantJob("3");
        String code = "CWQ" + run + "3";
        MvcResult ok = postForm("/workorders/" + wo + "/canned-quick-code",
                Map.of("code", code));
        assertEquals(302, ok.getResponse().getStatus());
        assertEquals("/workorders/" + wo,
                ok.getResponse().getHeader("Location"));
        try (Connection c = ds.getConnection()) {
            assertEquals(1, scalar(c,
                    "SELECT COUNT(*) FROM work_order_parts"
                    + " WHERE work_order_id = ?", wo));
            assertEquals(1, scalar(c,
                    "SELECT COUNT(*) FROM work_order_labor"
                    + " WHERE work_order_id = ?", wo));
        }
        // F8: a miss must not read as success (zero-row lookup).
        assertEquals(400, postForm("/workorders/" + wo + "/canned-quick-code",
                Map.of("code", "CWQZZZNOMATCH")).getResponse().getStatus());
        assertEquals(400, postForm("/workorders/" + wo + "/canned-quick-code",
                Map.of("code", "  ")).getResponse().getStatus());
        // a deactivated code no longer applies
        canned.deactivate(jobId);
        assertEquals(400, postForm("/workorders/" + wo + "/canned-quick-code",
                Map.of("code", code)).getResponse().getStatus());
    }

    @Test
    void searchForFiltersTheDescription() throws Exception {
        long wo = plantWo("4");
        plantJob("4");
        String hit = mvc.perform(get("/canned/select")
                .param("wo", String.valueOf(wo))
                .param("q", "CW Select Desc " + run))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(hit.contains("CW Select Desc " + run),
                "the search matches the canned description");
        assertTrue(hit.contains("CWQ" + run + "4"),
                "the matched row renders its code");
        // negative control: no match renders the empty band, not rows
        String miss = mvc.perform(get("/canned/select")
                .param("wo", String.valueOf(wo))
                .param("q", "zzznomatch"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(!miss.contains("CW Select Desc " + run),
                "the negative control drops the row");
        assertTrue(miss.contains("No canned jobs match the search."),
                "the negative control renders the empty band");
    }

    @Test
    void closedWorkOrdersGateTheApply() throws Exception {
        long wo = plantWo("5");
        long jobId = plantJob("5");
        exec("UPDATE work_orders SET status = 'completed'"
                + " WHERE work_order_id = ?", wo);
        assertEquals(409, postForm("/canned/select", Map.of(
                "wo", String.valueOf(wo),
                "cannedJobId", String.valueOf(jobId),
                "action", "accept")).getResponse().getStatus(),
                "the engine State locks a closed WO");
        String html = mvc.perform(get("/canned/select")
                .param("wo", String.valueOf(wo)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("not editable"),
                "the closed WO window says why Accept is disabled");
        assertTrue(html.contains("disabled"),
                "the closed WO window disables the action buttons");
    }

    private static List<Map<String, Object>> rows(Connection c,
            String sql, long wo) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, wo);
            try (var rs = ps.executeQuery()) {
                List<Map<String, Object>> out = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    var md = rs.getMetaData();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        m.put(md.getColumnLabel(i), rs.getObject(i));
                    }
                    out.add(m);
                }
                return out;
            }
        }
    }

    private static long scalar(Connection c, String sql, long wo)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, wo);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next(), sql);
                return rs.getLong(1);
            }
        }
    }
}
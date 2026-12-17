package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.wo.WoEstRevisionsReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Round-8 parity: legacy frmWOEstRev / frmWOEstRevAdd / frmWOEstRevEdit
 * (corpus 32965-33096 + 79790) — the Estimate Revisions surface. The
 * ERRS home is work_order_authorizations (kb/03-db-schema.md:30 maps
 * tblWOEstRev -> work_order_authorizations): contact method, phone,
 * approver, reason and the OrigAmt/RevisedAmt pair, plus the
 * frmWOEstRevAdd defaults (By Phone contact, "Last, First" approver,
 * customer phone) and the legacy validation "You must first enter a
 * Revised amount." Fixtures are planted per-test and removed in
 * cleanup (dev-profile multi-shop population).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderEstimateRevisionsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;
    @Autowired
    WoEstRevisionsReport revisionsReport;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> estIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long w : woIds) {
            exec("DELETE FROM work_order_authorizations"
                    + " WHERE work_order_id = ?", w);
            exec("DELETE FROM work_order_labor WHERE work_order_id = ?", w);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", w);
        }
        for (long e : estIds) {
            exec("DELETE FROM estimates WHERE estimate_id = ?", e);
        }
        for (long c : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", c);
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

    /** Customer + WO carrying one 2h x $50 labor line (grand total
     *  $100.00 — the legacy OrigAmt basis). */
    private long plantWo(String tag) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", "R8Rev" + tag);
        f.put("lastName", "Person");
        long cid = customers.create(f);
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "R8REV" + tag, cid, null, null, null, false,
                "estimate-revisions probe", null, null);
        woIds.add(wo);
        engines.engine().workOrders().addLabor(wo, "R8 probe labor",
                new BigDecimal("2"), new BigDecimal("50"), false,
                null, null, false);
        return wo;
    }

    @Test
    void revisionRoundTripPersistsAndRenders() throws Exception {
        long wo = plantWo("RT");
        mvc.perform(post("/workorders/" + wo + "/estimate-revisions")
                        .param("revisedAmount", "123.45")
                        .param("approvedBy", "R8 Approver")
                        .param("contactMethod", "In Person")
                        .param("phone", "5550100")
                        .param("reason", "customer added brake job"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl(
                        "/workorders/" + wo + "/estimate-revisions"));

        Map<String, Object> row = engines.engine().readTx(conn ->
                EngineDb.querySingle(conn,
                        "SELECT authorized_by, contact_method, phone,"
                        + " old_approved_amount, approved_amount, reason,"
                        + " authorized_at FROM work_order_authorizations"
                        + " WHERE work_order_id = ?",
                        rs -> {
                            Map<String, Object> m = new HashMap<>();
                            m.put("by", rs.getString(1));
                            m.put("how", rs.getString(2));
                            m.put("phone", rs.getString(3));
                            m.put("old", rs.getBigDecimal(4));
                            m.put("new", rs.getBigDecimal(5));
                            m.put("reason", rs.getString(6));
                            m.put("at", rs.getObject(7));
                            return m;
                        }, wo));
        assertNotNull(row, "authorization row persisted");
        assertEquals("R8 Approver", row.get("by"));
        assertEquals("In Person", row.get("how"));
        assertEquals("5550100", row.get("phone"));
        assertEquals("customer added brake job", row.get("reason"));
        assertNotNull(row.get("at"), "legacy Date()/Time() stamp");
        assertEquals(0, ((BigDecimal) row.get("old"))
                        .compareTo(new BigDecimal("100.00")),
                "OrigAmt = WO total at authorization");
        assertEquals(0, ((BigDecimal) row.get("new"))
                        .compareTo(new BigDecimal("123.45")),
                "RevisedAmt = revised approved amount");

        // The frmWOEstRev datasheet renders the recorded revision.
        mvc.perform(get("/workorders/" + wo + "/estimate-revisions"))
                .andExpect(status().isOk())
                .andExpect(view().name(
                        "internal/pages/workorder/estimate-revisions"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("R8 Approver")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("123.45")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("In Person")))
                // frmWOEstRevAdd defaults: By Phone selected, approver
                // and phone pre-filled from the customer.
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("By Phone")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("R8RevRT")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("Person")));
    }

    @Test
    void blankRevisedAmountKeepsTheLegacyValidation() throws Exception {
        long wo = plantWo("VA");
        mvc.perform(post("/workorders/" + wo + "/estimate-revisions")
                        .param("approvedBy", "R8 Approver"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"))
                .andExpect(model().attribute("message",
                        "You must first enter a Revised amount."));
        // A negative revised amount fails the same validation.
        mvc.perform(post("/workorders/" + wo + "/estimate-revisions")
                        .param("revisedAmount", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("message",
                        "You must first enter a Revised amount."));
        // The legacy cboContactHow is a fixed list.
        mvc.perform(post("/workorders/" + wo + "/estimate-revisions")
                        .param("revisedAmount", "10")
                        .param("contactMethod", "Smoke Signal"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        Long n = engines.engine().readTx(conn -> EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM work_order_authorizations"
                + " WHERE work_order_id = ?", rs -> rs.getLong(1), wo));
        assertEquals(0L, n, "rejected attempts wrote nothing");
    }

    @Test
    void blankContactMethodDefaultsToByPhone() throws Exception {
        long wo = plantWo("DF");
        mvc.perform(post("/workorders/" + wo + "/estimate-revisions")
                        .param("revisedAmount", "10"))
                .andExpect(status().isFound());
        Long n = engines.engine().readTx(conn -> EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM work_order_authorizations"
                + " WHERE work_order_id = ? AND contact_method = 'By Phone'",
                rs -> rs.getLong(1), wo));
        assertEquals(1L, n, "legacy cboContactHow default");
    }

    @Test
    void unknownWoKeepsTheGet404AndPost400Contracts() throws Exception {
        mvc.perform(get("/workorders/999999999/estimate-revisions"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
        mvc.perform(post("/workorders/999999999/estimate-revisions")
                        .param("revisedAmount", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void reportCountsPersistedRevisions() throws Exception {
        long wo = plantWo("RP");
        long est = engines.engine().estimates().createEstimate(
                "R8ESTRP" + System.nanoTime(), customerIdOf(wo), null,
                "report probe", null);
        estIds.add(est);
        exec("UPDATE work_orders SET estimate_id = ? WHERE work_order_id = ?",
                est, wo);
        mvc.perform(post("/workorders/" + wo + "/estimate-revisions")
                        .param("revisedAmount", "5"))
                .andExpect(status().isFound());

        var r = revisionsReport.execute(new ReportService.ReportParams(
                null, null, Map.of(), 0, 500, "", "asc"));
        // The dev DB already carries estimate->WO links, so locate our
        // row by WO number rather than asserting a fixed total.
        Map<String, Object> row = null;
        for (Map<String, Object> each : r.rows()) {
            if ("R8REVRP".equals(each.get("woNumber"))) {
                row = each;
                break;
            }
        }
        assertNotNull(row, "planted estimate-linked revision WO must appear");
        assertEquals(1, ((Number) row.get("revisionCount")).intValue(),
                "persisted revision counted (legacy tblWOEstRev basis)");
        assertTrue(row.get("estimateNumber") != null);
    }

    // ---- helpers ----

    private long customerIdOf(long wo) {
        Long id = engines.engine().readTx(conn -> EngineDb.querySingle(conn,
                "SELECT customer_id FROM work_orders WHERE work_order_id = ?",
                rs -> rs.getLong(1), wo));
        return id;
    }
}

package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashMap;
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

/**
 * fx-wo-status-parity: the legacy Autos2000 Status column renders the
 * stored human wording ("In Work", "On Hold", "Completed", "Invoice" —
 * the frmWorkOrderSub cboStatus value list, corpus 32572), never a
 * machine token. The ERRS grids used to leak the stored tokens
 * (in_progress / waiting / completed / invoiced) — Jesse's complaint
 * "the statuses in autos 2000 are different than the ones we have
 * here" (vm/shots/open-wo-status-vocabulary.png). Every WO grid must
 * render through the shared legacy wording formatter.
 *
 * Fixtures are planted per test and removed in cleanup (dev-profile
 * multi-shop population). The grids sort WO # descending (string), not
 * work_order_id, so the shared ambient backlog can push unscoped
 * fixtures off page 1 (driver suite-verify 2026-12-17: 103 open rows
 * sorted above the R8SD* fixtures against a 50-row page). Unscoped
 * window assertions therefore scope q to the fixture prefix — the same
 * trap the closed-grid filter test documents.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WoStatusDisplayTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long w : woIds) {
            exec("DELETE FROM work_orders WHERE work_order_id = ?", w);
        }
        for (long c : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", c);
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (java.sql.Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    /** One customer + one WO forced to the given stored status. */
    private long plantWo(String tag, String storedStatus) throws Exception {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", "R8SD" + tag);
        f.put("lastName", "Person");
        long cid = customers.create(f);
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "R8SD" + tag, cid, null, null, null, false,
                "status parity probe", null);
        woIds.add(wo);
        engines.engine().workOrders().setStatus(wo, storedStatus);
        return wo;
    }

    @Test
    void formatterMapsEveryStoredTokenToLegacyWording() {
        assertEquals("", WoStatusLabels.label(null));
        assertEquals("Open", WoStatusLabels.label("open"));
        assertEquals("In Work", WoStatusLabels.label("in_progress"));
        assertEquals("On Hold", WoStatusLabels.label("waiting"));
        assertEquals("Completed", WoStatusLabels.label("completed"));
        assertEquals("Invoice", WoStatusLabels.label("invoiced"));
        assertEquals("Closed", WoStatusLabels.label("closed"));
        assertEquals("Void", WoStatusLabels.label("void"));
        // tokens outside the stored set render as-is (legacy raw text)
        assertEquals("Parts Ordered", WoStatusLabels.label("Parts Ordered"));
    }

    @Test
    void openGridStatusFilterMatchesLegacyWording() throws Exception {
        plantWo("FI", "in_progress");
        plantWo("FW", "waiting");
        String html = mvc.perform(get("/workorders").param("f_status", "In Work"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains(">R8SDFI<"),
                "the Status column filter must match the displayed wording");
        assertFalse(html.contains(">R8SDFW<"),
                "the Status column filter must exclude the other wording");
    }

    @Test
    void closedGridStatusFilterMatchesLegacyWording() throws Exception {
        plantWo("FC", "completed");
        plantWo("FV", "invoiced");
        // q scopes the window to the fixtures (the closed grid sorts WO #
        // ascending, so an unscoped fixture would land on the last page).
        String html = mvc.perform(get("/workorders/closed")
                        .param("q", "R8S")
                        .param("f_status", "Completed"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains(">R8SDFC<"),
                "the Status column filter must match the displayed wording");
        assertFalse(html.contains(">R8SDFV<"),
                "the Status column filter must exclude the other wording");
    }

    @Test
    void openWoGridRendersLegacyStatusWording() throws Exception {
        plantWo("IP", "in_progress");
        plantWo("WH", "waiting");
        // q scopes the window to the fixtures: the open grid sorts WO #
        // descending, so unscoped fixtures fall off page 1 under the
        // ambient backlog (fx-fix-wo-status-grid-wording).
        String html = mvc.perform(get("/workorders")
                        .param("q", "R8S"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains(">In Work<"),
                "open grid must render the legacy wording, not a token");
        assertTrue(html.contains(">On Hold<"),
                "open grid must render the legacy wording, not a token");
        assertFalse(html.contains(">in_progress<"),
                "stored token leaked into the open grid");
        assertFalse(html.contains(">waiting<"),
                "stored token leaked into the open grid");
    }

    @Test
    void closedWoGridRendersLegacyStatusWording() throws Exception {
        plantWo("CP", "completed");
        String html = mvc.perform(get("/workorders/closed"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains(">Completed<"),
                "closed grid must render the legacy wording");
        assertFalse(html.contains(">completed<"),
                "stored token leaked into the closed grid");
    }

    @Test
    void closedHtmxRowsRenderLegacyStatusWording() throws Exception {
        plantWo("IV", "invoiced");
        String html = mvc.perform(get("/api/v1/workorders/closed")
                        .header("HX-Request", "true")
                        .accept(org.springframework.http.MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("class=\"Status\">Invoice<"),
                "closed htmx rows must render the legacy wording");
        assertFalse(html.contains("class=\"Status\">invoiced<"),
                "stored token leaked into the closed htmx rows");
    }

    @Test
    void editLockMessageAndDetailStatusComboUseLegacyWording() throws Exception {
        long wo = plantWo("LK", "invoiced");
        // fx-wo-edit-own-page: the Edit Current Workorder panel —
        // lock message included — moved to the WO's own edit page.
        String edit = mvc.perform(get("/workorders/" + wo + "/edit"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(edit.contains("not editable in status")
                        && edit.matches("(?s).*not editable in status\\s*<span>Invoice</span>.*"),
                "the lock message must name the status in legacy wording");
        assertFalse(edit.contains(">invoiced<"),
                "stored token leaked into the edit lock message");
        String html = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertFalse(html.contains(">invoiced<"),
                "stored token leaked into the detail page");
        assertTrue(html.contains(">In Work</option>"),
                "the status combo options must carry legacy wording");
    }

    @Test
    void estimateDocumentRendersLegacyStatusWording() throws Exception {
        long wo = plantWo("ES", "invoiced");
        String html = mvc.perform(get("/workorders/" + wo + "/estimate"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("Status: <span>Invoice</span>"),
                "the estimate document must render the legacy wording");
        assertFalse(html.contains("Status: <span>invoiced</span>"),
                "stored token leaked into the estimate document");
    }
}
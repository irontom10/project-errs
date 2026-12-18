package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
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
 * fx-wo-detail-grids-display: the INLINE parts+labor section of
 * workorder/detail.html (Jesse Dec 17 re-flag, vm/shots/
 * wo-detail-parts-labor-inline.png + wo-18386-detail-panels.png). Pins
 * the display-parity contract: both stacked grids carry the shared
 * column-rhythm class, the inline descriptions clamp (blow-up windows
 * carry the full text), the tab bars wrap their action switchers apart
 * from the content tab, the expanded-detail anchors keep toolbar button
 * affordance, and the stylesheet carries the fixed-width rhythm, the
 * three-line clamp, the equal-height panel stretch and the action-group
 * separation. Geometry (one-line "Hours", clamp height, panel equality)
 * is asserted in the private-instance CDP probe chain, not here.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderDetailGridsDisplayTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;

    private final String run = String.valueOf(
            System.nanoTime() % 100000000L);
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> custIds = new ArrayList<>();

    /** Long enough to wrap into the legacy 18-line wall. */
    private static final String LONG_DESC =
            "INSPECTED UNIT FOR CUSTOMER COMPLAINT OF TRANSMISSION"
            + " SLIPPING. RETRIEVED TCM FAULT CODE P0883 - TCM POWER"
            + " INPUT SIGNAL HIGH. THIS FAULT CAUSES THE TCM TO"
            + " RESTRICT TRANSMISSION OPERATION TO THIRD GEAR WITHOUT"
            + " OPERATOR COMMAND AND STORES A DEFAULT VALUE IN MEMORY.";

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : woIds) {
            exec("DELETE FROM work_order_labor WHERE work_order_id = ?", id);
            exec("DELETE FROM work_order_parts WHERE work_order_id = ?", id);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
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
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", "WDG" + run + tag);
        f.put("lastName", "GridsDisplay");
        long cid = customers.create(f);
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "WDG" + run + tag, cid, null, null, null, false,
                "grids display probe", null, null);
        woIds.add(wo);
        engines.engine().workOrders().addLabor(wo, LONG_DESC,
                new java.math.BigDecimal("0"),
                new java.math.BigDecimal("135"), false, null, null, false);
        exec("INSERT INTO work_order_parts (work_order_id, line_number,"
                + " description, quantity, unit_price, unit_cost)"
                + " VALUES (?, 1, ?, 2, 2.32, 1.40)", wo, LONG_DESC);
        return wo;
    }

    private String html(long wo) throws Exception {
        return mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    private static int count(String html, String needle) {
        int n = 0;
        int i = html.indexOf(needle);
        while (i >= 0) {
            n++;
            i = html.indexOf(needle, i + needle.length());
        }
        return n;
    }

    private static String css(String path) throws Exception {
        try (InputStream in = WorkOrderDetailGridsDisplayTest.class
                .getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void inlineGridsShareTheColumnRhythmAndClampDescriptions()
            throws Exception {
        String html = html(plantWo("R"));
        assertEquals(2, count(html, "class=\"a2k-grid wo-lines-grid\""),
                "both stacked inline grids carry the shared rhythm class "
                + "(# / name / qty-or-hours / price-or-rate / ext)");
        assertEquals(2, count(html, "class=\"wo-desc-clamp\""),
                "both inline descriptions clamp; the blow-up windows "
                + "carry the full text (legacy grid-truncates pattern)");
        assertEquals(2, count(html, "<span class=\"wo-desc-clamp\" title="),
                "the clamped spans keep the full text on the title "
                + "tooltip");
        assertTrue(html.contains("<th class=\"num\">Hours</th>"),
                "the Hours header keeps the num convention on the th");
        assertTrue(html.contains("<th class=\"num\">Qty</th>"),
                "the parts Qty header keeps the num convention");
        String a2k = css("/static/css/a2k.css");
        assertTrue(a2k.contains(".wo-page .wo-lines-grid { table-layout:fixed; }"),
                "fixed layout pins the shared column widths");
        assertTrue(a2k.contains(".wo-page .wo-lines-grid th:nth-child(3)"),
                "the qty/hours column carries a fixed width so Hours "
                + "cannot wrap vertically letter-by-letter");
        assertTrue(a2k.contains("-webkit-line-clamp:3"),
                "the inline description clamps to three lines");
        assertTrue(a2k.contains(".wo-page .wo-lines-grid thead th"
                + " { white-space:nowrap; }"),
                "numeric headers stay on one line");
    }

    @Test
    void tabBarsSeparateActionSwitchersFromTheContentTab() throws Exception {
        String html = html(plantWo("T"));
        assertEquals(2, count(html, "<span class=\"wo-tab-actions\">"),
                "each tab bar wraps its action switchers (Search / "
                + "Print Order) apart from the content tab");
        assertEquals(2, count(html, "class=\"a2k-toolbtn wo-line-action\""),
                "the expanded parts/labor detail anchors keep toolbar "
                + "button affordance");
        String a2k = css("/static/css/a2k.css");
        assertTrue(a2k.contains(".wo-page .a2k-tabbar .wo-tab-actions"
                + " { display:flex; gap:2px; margin-left:10px; }"),
                "the action group sits behind a gap, not inside the tab run");
        assertTrue(a2k.contains(".wo-page .wo-line-action { margin-top:4px; }"),
                "the expanded-detail button keeps breathing room from "
                + "the grid it expands");
        assertTrue(css("/static/css/errs-native.css")
                        .contains(".wo-page .a2k-tabbar .wo-tab-actions"
                                + " .a2k-tab { border-color:#bda523; }"),
                "native theme gives the action switchers the toolbar "
                + "button border color");
    }

    @Test
    void infoPanelsEqualizeAndEmptyStatesStayBalanced() throws Exception {
        String html = html(plantWo("P"));
        assertTrue(html.contains("No sublets entered."),
                "the legacy empty-state row stays for empty sections");
        assertTrue(html.contains("class=\"a2k-panelbox wo-customer\"")
                && html.contains("class=\"a2k-panelbox wo-status\"")
                && html.contains("class=\"a2k-panelbox wo-vehicle\""),
                "the three frmWODetail info panels stay on one row");
        String a2k = css("/static/css/a2k.css");
        assertTrue(a2k.contains(".wo-page .wo-summary { align-items:stretch; }"),
                "Jesse: the panels share ONE height = the tallest "
                + "panel's height (boxes stretch, content top-aligned)");
        assertTrue(a2k.contains(".wo-page .wo-items { gap:6px; }"),
                "the stacked line sections tighten so the empty parts "
                + "pane leaves no dead band");
        assertTrue(a2k.contains(".wo-page .a2k-grid .wo-empty"
                + " { padding:2px 6px; }"),
                "the legacy empty-state row stays, compactly spaced");
    }
}
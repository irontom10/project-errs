package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
 * fx-wo-labor-detail-display: the expanded WO labor/parts blow-up
 * windows (legacy frmWorkOrderLabor / frmWorkOrderParts, vm/shots/
 * wo-labor-detail-blowup.png + partsblowup.png) pinned against the
 * live dev-profile render. The legacy captures cut long descriptions
 * mid-word and left the window a dead void; the ERRS windows must wrap
 * the description column, keep the parity chrome (maroon grid band,
 * a2k-hl highlight convention, toolbar pair) and never interpolate raw
 * scale-8 hours / scale-4 money. The labor toolbar pair must point at
 * the two distinct legacy surfaces: Labor Type Quick List
 * (acLaborQuickList/acViewLaborType -> the type-list report, per the
 * frmWODetail menu parity) and Find Labor Type (acFindLaborType ->
 * frmLaborTypeSearch, the /labor search surface).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderLineWindowTest {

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

    /** Long enough to truncate mid-word in the legacy blow-up. */
    private static final String LONG_DESC =
            "INSPECT UNIT FOR CUSTOMER COMPLAINT OF TRANSMISSION"
            + " SLIPPING. RETRIEVED TCM FAULT CODE P0883 - TCM POWER"
            + " INPUT SIGNAL HIGH. THIS FAULT CAUSES THE TCM TO"
            + " RESTRICT TRANSMISSION OPERATION TO THIRD GEAR WITHOUT"
            + " OPERATOR COMMAND AND STORES A DEFAULT VALUE IN MEMORY.";

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : woIds) {
            // child rows first: fk_wo_labor_order / fk_wo_parts_order
            // have no ON DELETE CASCADE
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
        f.put("firstName", "WLW" + run + tag);
        f.put("lastName", "LineWindow");
        long cid = customers.create(f);
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "WLW" + run + tag, cid, null, null, null, false,
                "line window probe", null, null);
        woIds.add(wo);
        engines.engine().workOrders().addLabor(wo, LONG_DESC,
                new java.math.BigDecimal("2.50000000"),
                new java.math.BigDecimal("85"), false, null, null, false);
        exec("INSERT INTO work_order_parts (work_order_id, line_number,"
                + " description, quantity, unit_price, unit_cost)"
                + " VALUES (?, 1, ?, 1.5, 12.5, 7.25)", wo, LONG_DESC);
        return wo;
    }

    private String html(String url) throws Exception {
        return mvc.perform(get(url))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    @Test
    void laborWindowWrapsDescriptionsAndStripsHours() throws Exception {
        long wo = plantWo("L1");
        String html = html("/workorders/" + wo + "/labor");
        assertTrue(html.contains("class=\"a2k-hl wo-desc\""),
                "the description cell keeps the a2k-hl highlight "
                + "convention and carries the wrapping class");
        assertTrue(html.contains(">2.5<"),
                "hours render stripped (2.50000000 -> 2.5)");
        assertFalse(html.contains("2.50000000"),
                "no raw scale-8 hours interpolation");
        assertTrue(html.contains("<th class=\"num\">Time</th>"),
                "numeric headers carry the num convention");
        assertTrue(html.contains("$212.50"),
                "the hours x rate row context stays (2.5 x 85.00)");
        assertTrue(html.contains("1 labor line"),
                "the window foot carries the line count");
        assertTrue(html.contains("wo-line-pad"),
                "the window shell fills the desktop instead of "
                + "leaving a dead void");
    }

    @Test
    void laborToolbarPairPointsAtDistinctLegacySurfaces() throws Exception {
        long wo = plantWo("L2");
        String html = html("/workorders/" + wo + "/labor");
        assertTrue(html.contains("href=\"/reports/view/labor-type-list\""),
                "Quick List opens the labor type list report "
                + "(legacy acLaborQuickList/acViewLaborType)");
        assertTrue(html.contains("href=\"/labor?wo=" + wo + "\""),
                "Find Labor Type opens the labor type search scoped "
                + "to this WO (legacy acFindLaborType)");
    }

    @Test
    void partsWindowStripsQuantitiesAndFormatsMoney() throws Exception {
        long wo = plantWo("P1");
        String html = html("/workorders/" + wo + "/parts");
        assertTrue(html.contains("class=\"wo-desc\""),
                "the description cell carries the wrapping class");
        assertTrue(html.contains(">1.5<"),
                "quantity renders stripped (1.5000 -> 1.5)");
        assertFalse(html.contains("1.5000"),
                "no raw scale-4 quantity interpolation");
        assertTrue(html.contains("<th class=\"num\">Quantity</th>"),
                "numeric headers carry the num convention");
        assertTrue(html.contains("$7.25"),
                "unit cost renders as money, not raw scale-4");
        assertTrue(html.contains("$12.50"),
                "retail renders as money, not raw scale-4");
        assertTrue(html.contains("$18.75"),
                "ext price stays qty x retail");
        assertTrue(html.contains("1 part line"),
                "the window foot carries the line count");
        assertTrue(html.contains("wo-line-pad"),
                "the window shell fills the desktop");
    }
}

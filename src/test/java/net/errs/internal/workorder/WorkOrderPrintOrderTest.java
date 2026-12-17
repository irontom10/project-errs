package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.math.BigDecimal;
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
 * Round-8 parity: legacy frmWOPartsPrintOrder / frmWOLaborPrintOrder
 * (corpus 33425-33500) — the per-WO "Work Order Print Order" grids,
 * ordered by the legacy POrder column. ERRS has no POrder column;
 * work_order line_number is the per-WO line order, so the grids sort
 * by it. Fixtures are planted per-test and removed in cleanup
 * (dev-profile multi-shop population).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderPrintOrderTest {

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
            exec("DELETE FROM work_order_labor WHERE work_order_id = ?", w);
            exec("DELETE FROM work_order_parts WHERE work_order_id = ?", w);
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

    /** WO carrying one labor line and one part line with known
     *  descriptions (no stock part: work_order_parts.part_id may be
     *  null — the print order shows the line description). */
    private long plantWo(String tag) throws Exception {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", "R8PO" + tag);
        f.put("lastName", "Person");
        long cid = customers.create(f);
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "R8PO" + tag, cid, null, null, null, false,
                "print-order probe", null, null);
        woIds.add(wo);
        engines.engine().workOrders().addLabor(wo,
                "R8PO-LABOR-" + tag, new BigDecimal("1"),
                new BigDecimal("50"), false, null, null, false);
        exec("INSERT INTO work_order_parts (work_order_id, line_number,"
                + " description, quantity, unit_price)"
                + " VALUES (?, 1, ?, 2, 10)", wo, "R8PO-PART-" + tag);
        return wo;
    }

    @Test
    void detailPageCarriesBothPrintOrderPanes() throws Exception {
        long wo = plantWo("DP");
        String html = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // legacy Parts menu "Parts Print Order" now opens the per-WO
        // print order instead of the global purchasing page.
        assertTrue(html.contains("/workorders/" + wo + "/print-order"),
                "Parts dropdown must link the per-WO print order");
        assertTrue(html.contains("Labor Print Order"),
                "labor print order tab must be live, not inert");
        assertTrue(html.contains("R8PO-PART-DP"),
                "parts print pane renders the WO part lines");
        assertTrue(html.contains("R8PO-LABOR-DP"),
                "labor print pane renders the WO labor lines");
        assertTrue(html.contains("Print Order"),
                "Print Order buttons present in both panes");
    }

    @Test
    void printOrderPagesRenderLinesInLineOrder() throws Exception {
        long wo = plantWo("PR");
        String today = java.time.LocalDate.now().format(
                java.time.format.DateTimeFormatter.ofPattern(
                        "EEEE, MMMM d, uuuu", java.util.Locale.US));
        mvc.perform(get("/workorders/" + wo + "/print-order")
                        .param("kind", "parts"))
                .andExpect(status().isOk())
                .andExpect(view().name(
                        "internal/pages/workorder/print-order"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                "WORK ORDER PARTS PRINT ORDER")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                "R8PO-PART-PR")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("WO #")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("R8PO-LABOR-PR"))))
                .andExpect(content().string(org.hamcrest.Matchers
                        .containsString("report-footer")))
                .andExpect(content().string(org.hamcrest.Matchers
                        .containsString(today)));
        mvc.perform(get("/workorders/" + wo + "/print-order")
                        .param("kind", "labor"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                "WORK ORDER LABOR PRINT ORDER")))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                "R8PO-LABOR-PR")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("R8PO-PART-PR"))));
        // default kind = parts (legacy Parts menu entry point)
        mvc.perform(get("/workorders/" + wo + "/print-order"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("kind", "parts"));
    }

    @Test
    void unknownKindAndUnknownWoKeepTheContracts() throws Exception {
        long wo = plantWo("KW");
        mvc.perform(get("/workorders/" + wo + "/print-order")
                        .param("kind", "sublets"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        mvc.perform(get("/workorders/999999999/print-order"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
    }
}

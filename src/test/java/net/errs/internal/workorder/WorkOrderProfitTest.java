package net.errs.internal.workorder;

import static org.hamcrest.Matchers.containsString;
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
 * Round-8 parity: legacy frmWOProfit / frmWOProfitAll (corpus
 * 33991-34160 + 79800 "Profit For Work Order Number") — the per-WO
 * profit window with the legacy field formulas (PartProfit = PSell -
 * PCost, LaborProfit = LGross - EmpCost, WOProfit = PartProfit +
 * LaborProfit, legacy IIf(den=0,1,...) percentages) and the legacy
 * note "These Totals Do NOT Include Hazard, Core, or FET Charges".
 * Fixtures are planted per-test and removed in cleanup (dev-profile
 * multi-shop population).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderProfitTest {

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
            exec("DELETE FROM work_order_sublets WHERE work_order_id = ?", w);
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

    /** WO carrying known cost/revenue on all three families:
     *  parts 2 x $10 sell / $6 cost, labor 1h x $50, sublet
     *  $100 sell / $60 cost. */
    private long plantWo(String tag) throws Exception {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", "R8PF" + tag);
        f.put("lastName", "Person");
        long cid = customers.create(f);
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "R8PF" + tag, cid, null, null, null, false,
                "profit probe", null, null);
        woIds.add(wo);
        engines.engine().workOrders().addLabor(wo,
                "R8PF labor", new BigDecimal("1"), new BigDecimal("50"),
                false, null, null, false);
        exec("INSERT INTO work_order_parts (work_order_id, line_number,"
                + " description, quantity, unit_price, unit_cost)"
                + " VALUES (?, 1, 'R8PF part', 2, 10, 6)", wo);
        exec("INSERT INTO work_order_sublets (work_order_id, line_number,"
                + " description, sale_price, cost) VALUES (?, 1,"
                + " 'R8PF sublet', 100, 60)", wo);
        return wo;
    }

    @Test
    void profitWindowRendersTheLegacyFieldSet() throws Exception {
        long wo = plantWo("RT");
        String today = java.time.LocalDate.now().format(
                java.time.format.DateTimeFormatter.ofPattern(
                        "EEEE, MMMM d, uuuu", java.util.Locale.US));
        mvc.perform(get("/workorders/" + wo + "/profit"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/profit"))
                .andExpect(model().attribute("profit",
                        org.hamcrest.Matchers.notNullValue()))
                .andExpect(content().string(containsString("WORK ORDER PROFIT")))
                .andExpect(content().string(containsString(
                        "Do NOT Include Hazard, Core, or FET Charges")))
                .andExpect(content().string(containsString("report-footer")))
                .andExpect(content().string(containsString(today)))
                // parts: 2 x 10 = 20.00 sell, 2 x 6 = 12.00 cost,
                // profit 8.00
                .andExpect(content().string(containsString("20.00")))
                .andExpect(content().string(containsString("12.00")))
                .andExpect(content().string(containsString("8.00")))
                // labor: 1h x 50 = 50.00 retail, cost 0 (no employee
                // pay in schema), profit = retail
                .andExpect(content().string(containsString("50.00")))
                // WO profit = 8.00 + 50.00 = 58.00
                .andExpect(content().string(containsString("58.00")))
                // sublets: 100.00 sell / 60.00 cost
                .andExpect(content().string(containsString("100.00")))
                .andExpect(content().string(containsString("60.00")))
                // legacy IIf(den=0,1,...) percentage convention:
                // parts 8/20 = 40.0%, labor cost 0 -> 100.0%
                .andExpect(content().string(containsString("40.0%")))
                .andExpect(content().string(containsString("100.0%")))
                // employee-cost delta is documented on the page
                .andExpect(content().string(containsString(
                        "no ERRS schema field")));
    }

    @Test
    void woDetailOpensThePerWoProfitWindow() throws Exception {
        long wo = plantWo("LN");
        String html = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(
                html.contains("/workorders/" + wo + "/profit"),
                "WO detail menu must open the per-WO profit window");
    }

    @Test
    void unknownWoKeepsThe404Contract() throws Exception {
        mvc.perform(get("/workorders/999999999/profit"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
    }
}

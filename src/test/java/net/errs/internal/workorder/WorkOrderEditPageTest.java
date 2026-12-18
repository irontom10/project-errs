package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * fx-wo-edit-own-page (Jesse Dec 17): the "Edit Current Workorder"
 * panel leaves the WO detail for its own page — /workorders/{id}/edit,
 * the legacy frmWorkordersEdit window the WO detail's Edit Work Order
 * toolbar button opened as a separate window (acEditWorkOrder, corpus
 * 56979-56980). Pins: the new page renders the same schema-backed
 * field subset (sales tax rate, tax exempt, received/required/finished
 * dates, mileage in/out, PO reference) + Update POST + the Set New
 * Reminder affordance + the linesEditable lock gate; the Update
 * round-trips through the existing POST; record-nav resolves on both
 * the detail and the edit page.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderEditPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;

    private final String run = String.valueOf(
            System.nanoTime() % 100000000L);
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
        woIds.clear();
        custIds.clear();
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

    private long exec2(String sql, Object... args) throws Exception {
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

    private Map<String, Object> row(String sql, Object... args)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                rs.next();
                java.sql.ResultSetMetaData md = rs.getMetaData();
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    m.put(md.getColumnLabel(i), rs.getObject(i));
                }
                return m;
            }
        }
    }

    /** One customer + one WO carrying the panel's field subset. */
    private long plantWo(String tag, String status) throws Exception {
        long cid = exec2("INSERT INTO customers (customer_kind,"
                + " first_name, last_name) VALUES ('person', ?, 'EditPage')",
                "WOEP" + tag + run);
        custIds.add(cid);
        long wo = exec2("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, status, sales_tax_rate,"
                + " odometer_in, odometer_out, purchase_order_reference,"
                + " received_at, required_at) VALUES (?, ?, ?, ?, 8.25,"
                + " 61233, 0, ?, NOW(6), NOW(6) + INTERVAL 1 DAY)",
                shop.shopId(), "WOEP" + tag + run, cid, status,
                "PO-EP-" + tag + run);
        woIds.add(wo);
        return wo;
    }

    private String number(long wo) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT work_order_number FROM work_orders"
                     + " WHERE work_order_id = ?")) {
            ps.setLong(1, wo);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    @Test
    void editPageRendersTheFieldSubsetAndChrome() throws Exception {
        long wo = plantWo("A", "open");
        String html = mvc.perform(get("/workorders/" + wo + "/edit"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        // shared titlebar carries the WO number (driver spec)
        assertTrue(html.contains("Edit Work Order " + number(wo)),
                "the titlebar reads Edit Work Order <number>");
        // the schema-backed field subset, verbatim from the panel
        for (String name : List.of("salesTaxRate", "taxExempt",
                "receivedAt", "requiredAt", "completedAt", "odometerIn",
                "odometerOut", "poNumber")) {
            assertTrue(html.contains("name=\"" + name + "\""),
                    "the field subset must carry " + name);
        }
        assertTrue(html.contains("value=\"8.250000\""),
                "sales tax rate renders from sales_tax_rate");
        assertTrue(html.contains("value=\"61233\""),
                "mileage renders from odometer_in");
        assertTrue(html.contains("value=\"PO-EP-A" + run + "\""),
                "PO number renders from purchase_order_reference");
        assertTrue(html.contains(">Update</button>"),
                "the form submits Update to the existing POST");
        assertTrue(html.contains("Set New<br>Reminder"),
                "the Set New Reminder affordance carries over");
        assertTrue(html.contains("href=\"/workorders/" + wo + "\""),
                "the page links back to the WO detail");
    }

    @Test
    void updateRoundTripsThroughTheExistingPost() throws Exception {
        long wo = plantWo("B", "open");
        MvcResult res = mvc.perform(post("/workorders/" + wo + "/edit")
                        .param("salesTaxRate", "7.5")
                        .param("taxExempt", "true")
                        .param("receivedAt", "2026-01-02")
                        .param("requiredAt", "2026-01-05")
                        .param("completedAt", "2026-01-03")
                        .param("odometerIn", "100")
                        .param("odometerOut", "150")
                        .param("poNumber", "PO-RT-" + run))
                .andExpect(status().isFound()).andReturn();
        assertEquals("/workorders/" + wo,
                res.getResponse().getHeader("Location"),
                "Update returns to the WO detail");
        Map<String, Object> row = row("SELECT sales_tax_rate,"
                + " tax_exempt, received_at, required_at, completed_at,"
                + " odometer_in, odometer_out, purchase_order_reference"
                + " FROM work_orders WHERE work_order_id = ?", wo);
        assertEquals(0, new java.math.BigDecimal("7.5").compareTo(
                (java.math.BigDecimal) row.get("sales_tax_rate")));
        assertEquals(true, row.get("tax_exempt") instanceof Boolean b ? b
                : ((Number) row.get("tax_exempt")).intValue() != 0);
        assertEquals("2026-01-02",
                row.get("received_at").toString().substring(0, 10));
        assertEquals("2026-01-05",
                row.get("required_at").toString().substring(0, 10));
        assertEquals("2026-01-03",
                row.get("completed_at").toString().substring(0, 10));
        assertEquals(100L, ((Number) row.get("odometer_in")).longValue());
        assertEquals(150L, ((Number) row.get("odometer_out")).longValue());
        assertEquals("PO-RT-" + run,
                row.get("purchase_order_reference"));
        // the edited values render back on the page (ISO for the date
        // inputs, legacy US format nowhere in the edit inputs)
        String html = mvc.perform(get("/workorders/" + wo + "/edit"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("value=\"7.500000\""));
        assertTrue(html.contains("value=\"2026-01-02\""));
        assertTrue(html.contains("value=\"2026-01-05\""));
        assertTrue(html.contains("value=\"2026-01-03\""));
        assertTrue(html.contains("value=\"100\""));
        assertTrue(html.contains("value=\"150\""));
        assertTrue(html.contains("value=\"PO-RT-" + run + "\""));
        // and the detail page shows the edited PO (Customer Info row)
        String detail = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(detail.contains("PO-RT-" + run),
                "the round trip is visible on the WO detail");
    }

    @Test
    void closedWoLocksThePageAndRejectsTheUpdate() throws Exception {
        long wo = plantWo("C", "open");
        exec("UPDATE work_orders SET status = 'invoiced'"
                + " WHERE work_order_id = ?", wo);
        String html = mvc.perform(get("/workorders/" + wo + "/edit"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("not editable in status")
                        && html.matches(
                        "(?s).*not editable in status\\s*<span>Invoice</span>.*"),
                "the lock message names the status in legacy wording");
        assertFalse(html.contains("name=\"salesTaxRate\""),
                "a closed WO renders no edit form");
        assertFalse(html.contains(">Update</button>"),
                "a closed WO renders no Update button");
        assertFalse(html.contains(">invoiced<"),
                "the stored token must not leak");
        // the engine gate still answers the POST with the lock State
        assertEquals(409, mvc.perform(post("/workorders/" + wo + "/edit")
                        .param("salesTaxRate", "1"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void recordNavResolvesOnTheEditAndDetailPages() throws Exception {
        long first = plantWo("D", "open");
        long second = plantWo("E", "open");
        String edit = mvc.perform(get("/workorders/" + second + "/edit"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(edit.contains("Previous record"),
                "the edit page carries record navigation");
        assertTrue(edit.contains("href=\"/workorders/" + first + "\""),
                "Previous record links to the neighbour WO");
        // the detail page's record nav survives the panel removal
        String detail = mvc.perform(get("/workorders/" + second))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(detail.contains("Previous record"),
                "record-nav still resolves on the WO detail");
    }
}

package net.errs.internal.workorder;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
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
 * Round-8 parity: legacy frmWOLaborReminders (corpus 33425-33460:
 * Labor Type combo bound to tblLaborTypes, txtDueFrom/txtDueTo "Due
 * Between") opened from the WO detail. The labor-line list filters by
 * labor code (legacy cboLaborID); the reminder list is the legacy
 * "Customer Reminders List" scoped by the WO's CustomerID/VehicleID
 * (corpus 12411) with the Due Between predicate (corpus 81837).
 * Fixtures are planted per-test and removed in cleanup.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderLaborRemindersTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;
    @Autowired
    ShopContext shop;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
    private final List<Long> planIds = new ArrayList<>();
    private final List<Long> reminderIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : reminderIds) {
            exec("DELETE FROM maintenance_reminders WHERE reminder_id = ?", id);
        }
        for (long id : planIds) {
            exec("DELETE FROM maintenance_plans WHERE maintenance_plan_id = ?", id);
        }
        for (long w : woIds) {
            exec("DELETE FROM work_order_labor WHERE work_order_id = ?", w);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", w);
        }
        for (long id : assetIds) {
            exec("DELETE FROM assets WHERE asset_id = ?", id);
        }
        for (long c : custIds) {
            exec("DELETE FROM customer_contacts WHERE customer_id = ?", c);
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

    private long scalar(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             java.sql.Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next(), sql);
            return rs.getLong(1);
        }
    }

    private Long assetOf(long wo) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT asset_id FROM work_orders WHERE work_order_id = ?")) {
            ps.setLong(1, wo);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        }
    }

    /** WO + vehicle + one labor line bound to an existing labor code. */
    private long plantWo(String tag, boolean withVehicle) throws Exception {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", "R8LR" + tag);
        f.put("lastName", "Person");
        long cid = customers.create(f);
        custIds.add(cid);
        Long assetId = null;
        if (withVehicle) {
            exec("INSERT INTO assets (unit_number, manufacturer, model)"
                    + " VALUES (?, 'R8LR', 'R8LR')", "R8LRVEH" + tag);
            assetId = scalar("SELECT LAST_INSERT_ID()");
            assetIds.add(assetId);
        }
        long wo = engines.engine().workOrders().createWo(
                "R8LR" + tag, cid, assetId, null, null, false,
                "labor reminders probe", null, null);
        woIds.add(wo);
        long codeId = scalar("SELECT labor_code_id FROM labor_codes"
                + " WHERE active = TRUE ORDER BY labor_code_id LIMIT 1");
        engines.engine().workOrders().addLabor(wo,
                "R8LR labor " + tag, new BigDecimal("1.5"),
                new BigDecimal("60"), false, codeId, null, false);
        return wo;
    }

    /** Active reminder for the WO's customer (+ vehicle when scoped). */
    private long plantReminder(String tag, long wo, LocalDate due)
            throws Exception {
        long planId;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO maintenance_plans (shop_id, name,"
                     + " interval_days) VALUES (?, ?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, shop.shopId());
            ps.setString(2, "R8LR plan " + tag);
            ps.setInt(3, 90);
            ps.executeUpdate();
            try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                planId = rs.getLong(1);
            }
        }
        planIds.add(planId);
        long customerId = scalar("SELECT customer_id FROM work_orders"
                + " WHERE work_order_id = " + wo);
        Long assetId = assetOf(wo);
        long reminderId;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO maintenance_reminders (maintenance_plan_id,"
                     + " asset_id, customer_id, next_due_on, status, shop_id)"
                     + " VALUES (?, ?, ?, ?, 'active', ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, planId);
            // asset_id is NOT NULL: a vehicle-less WO reminder hangs on
            // a planted throwaway asset (cleaned up with the fixture).
            long asset = assetId != null ? assetId
                    : throwawayAsset();
            ps.setLong(2, asset);
            ps.setLong(3, customerId);
            ps.setDate(4, java.sql.Date.valueOf(due));
            ps.setLong(5, shop.shopId());
            ps.executeUpdate();
            try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                reminderId = rs.getLong(1);
            }
        }
        reminderIds.add(reminderId);
        return reminderId;
    }

    private long throwawayAsset() throws Exception {
        exec("INSERT INTO assets (unit_number, manufacturer, model)"
                + " VALUES ('R8LRTHROW', 'R8LR', 'R8LR')");
        long id = scalar("SELECT LAST_INSERT_ID()");
        assetIds.add(id);
        return id;
    }

    @Test
    void laborReminderWindowRendersLaborAndReminders() throws Exception {
        long wo = plantWo("RT", true);
        plantReminder("RT", wo, LocalDate.of(2026, 6, 15));
        String html = mvc.perform(get("/workorders/" + wo + "/labor-reminders"))
                .andExpect(status().isOk())
                .andExpect(view().name(
                        "internal/pages/workorder/labor-reminders"))
                .andExpect(model().attributeExists("laborLines"))
                .andExpect(model().attributeExists("reminders"))
                .andExpect(content().string(containsString("Labor Reminders")))
                .andExpect(content().string(containsString("R8LR labor RT")))
                // legacy Due Between + Labor Type filter controls
                .andExpect(content().string(containsString("Due Between")))
                .andExpect(content().string(containsString("Labor Type")))
                .andExpect(content().string(containsString(
                        "R8LR plan RT")))
                .andExpect(content().string(containsString("2026-06-15")))
                // honest deltas documented on the page
                .andExpect(content().string(containsString("tblCRLabor")))
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("/workorders/" + wo),
                "window must link back to the work order");
    }

    @Test
    void laborCodeFilterNarrowsTheLineList() throws Exception {
        long wo = plantWo("LF", false);
        long codeId = scalar("SELECT labor_code_id FROM labor_codes"
                + " WHERE active = TRUE ORDER BY labor_code_id LIMIT 1");
        // second line WITHOUT a labor code — excluded by any filter
        engines.engine().workOrders().addLabor(wo,
                "R8LR uncoded LF", new BigDecimal("1"),
                new BigDecimal("50"), false, null, null, false);
        String all = mvc.perform(
                        get("/workorders/" + wo + "/labor-reminders"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(all.contains("R8LR uncoded LF"));
        String filtered = mvc.perform(get("/workorders/" + wo
                        + "/labor-reminders")
                        .param("laborCode", String.valueOf(codeId)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("R8LR labor LF")))
                .andExpect(content().string(not(
                        containsString("R8LR uncoded LF"))))
                .andReturn().getResponse().getContentAsString();
        assertTrue(filtered.contains("R8LR labor LF"));
    }

    @Test
    void dueBetweenFiltersTheReminderList() throws Exception {
        long wo = plantWo("DB", true);
        plantReminder("DB1", wo, LocalDate.of(2026, 1, 10));
        plantReminder("DB2", wo, LocalDate.of(2026, 6, 10));
        String jan = mvc.perform(get("/workorders/" + wo + "/labor-reminders")
                        .param("dueFrom", "2026-01-01")
                        .param("dueTo", "2026-02-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("R8LR plan DB1")))
                .andExpect(content().string(not(
                        containsString("R8LR plan DB2"))))
                .andReturn().getResponse().getContentAsString();
        assertTrue(jan.contains("R8LR plan DB1"));
        mvc.perform(get("/workorders/" + wo + "/labor-reminders")
                        .param("dueFrom", "2026-06-01")
                        .param("dueTo", "2026-12-31"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("R8LR plan DB2")))
                .andExpect(content().string(not(
                        containsString("R8LR plan DB1"))));
    }

    @Test
    void badDueDatesKeepThe400Contract() throws Exception {
        long wo = plantWo("BD", false);
        mvc.perform(get("/workorders/" + wo + "/labor-reminders")
                        .param("dueFrom", "not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        mvc.perform(get("/workorders/" + wo + "/labor-reminders")
                        .param("dueFrom", "2026-06-01")
                        .param("dueTo", "2026-01-01"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void unknownWoKeepsThe404Contract() throws Exception {
        mvc.perform(get("/workorders/999999999/labor-reminders"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
    }

    @Test
    void woDetailOpensTheLaborReminderWindow() throws Exception {
        long wo = plantWo("LN", false);
        String html = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("/workorders/" + wo + "/labor-reminders"),
                "WO detail System menu must open the labor reminders window");
    }
}

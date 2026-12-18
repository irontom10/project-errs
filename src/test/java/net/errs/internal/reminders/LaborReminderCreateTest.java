package net.errs.internal.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.labor.LaborService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Round-8 parity D: legacy frmCRCreateLabor/frmCRLaborSub
 *  ("Custom Labor Reminders", corpus 12398-12445; tblCRLabor
 *  LaborID/Days/Miles/AtWith/Run; generated set = tblRemindersSet)
 *  is labor-reminder CREATION, not just the read/list filter. ERRS
 *  hosts the rule on the existing plan/reminder tables: the labor
 *  code binds through the plan name, Days/Miles through
 *  interval_days/interval_miles and Run through active. The blueprint
 *  demands a generated reminder despite the 0 legacy rows, so the
 *  fixtures plant everything per-test and clean up in @AfterEach. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborReminderCreateTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    LaborService labor;
    @Autowired
    EngineHolder engines;

    private final String run = String.valueOf(
            System.nanoTime() % 100000000L);
    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
    private final List<Long> codeIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> planIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long cid : custIds) {
            exec("DELETE FROM maintenance_reminders WHERE customer_id = ?",
                    cid);
        }
        for (long id : planIds) {
            exec("DELETE FROM maintenance_reminders"
                    + " WHERE maintenance_plan_id = ?", id);
            exec("DELETE FROM maintenance_plans"
                    + " WHERE maintenance_plan_id = ?", id);
        }
        for (long id : woIds) {
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (long id : assetIds) {
            exec("DELETE FROM asset_customer_links WHERE asset_id = ?", id);
            exec("DELETE FROM assets WHERE asset_id = ?", id);
        }
        for (long id : custIds) {
            exec("DELETE FROM customer_contacts WHERE customer_id = ?", id);
            exec("DELETE FROM customers WHERE customer_id = ?", id);
        }
        for (long id : codeIds) {
            exec("DELETE FROM labor_codes WHERE labor_code_id = ?", id);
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

    /** Customer + one linked vehicle with a known odometer. */
    private long plantCustomerWithVehicle(long odo) throws Exception {
        long cid = customers.create(Map.of(
                "customerKind", "person",
                "firstName", "LRC" + run, "lastName", "LaborReminder"));
        custIds.add(cid);
        exec("INSERT INTO assets (unit_number, manufacturer, model)"
                + " VALUES (?, 'LRC', 'LRC')", "LRCVEH" + run);
        long asset = scalar("SELECT LAST_INSERT_ID()");
        assetIds.add(asset);
        exec("INSERT INTO asset_customer_links (asset_id, customer_id)"
                + " VALUES (?, ?)", asset, cid);
        if (odo > 0) {
            long wo = engines.engine().workOrders().createWo(
                    "LRCW" + run, cid, asset, null, null, false,
                    "labor reminder probe", null, null);
            woIds.add(wo);
            exec("UPDATE work_orders SET odometer_out = ?"
                    + " WHERE work_order_id = ?", odo, wo);
        }
        return cid;
    }

    private long plantCode(String suffix, String title) {
        long id = labor.createCode(new LaborService.CodeRequest(
                "ZLR" + run + suffix, title, null, null, true, true,
                null));
        codeIds.add(id);
        return id;
    }

    @Test
    void laborReminderGeneratesDueInstances() throws Exception {
        long cid = plantCustomerWithVehicle(500L);
        long code = plantCode("A", "Labor Reminder Alpha");

        var result = mvc.perform(post("/reminders/labor")
                .param("laborCodeId", String.valueOf(code))
                .param("customerId", String.valueOf(cid))
                .param("days", "30")
                .param("miles", "1000")
                .param("run", "true"))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        assertNotNull(result);

        // plan bound by the labor code name with Days/Miles/Run
        Long plan = scalar("SELECT maintenance_plan_id FROM maintenance_plans"
                + " WHERE name = 'ZLR" + run + "A Labor Reminder Alpha'");
        planIds.add(plan);
        assertEquals(30L, scalar("SELECT interval_days FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + plan));
        assertEquals(1000L, scalar("SELECT interval_miles FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + plan));
        assertTrue(scalar("SELECT active FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + plan) == 1L);

        // generated instance: due date + due mileage from last odo
        Long rem = scalar("SELECT reminder_id FROM maintenance_reminders"
                + " WHERE maintenance_plan_id = " + plan);
        assertEquals(LocalDate.now().plusDays(30).toString(),
                scalarStr("SELECT DATE_FORMAT(next_due_on,'%Y-%m-%d')"
                        + " FROM maintenance_reminders"
                        + " WHERE reminder_id = " + rem));
        assertEquals(1500L, scalar("SELECT next_due_mileage"
                + " FROM maintenance_reminders WHERE reminder_id = " + rem));
        assertEquals(cid, scalar("SELECT customer_id FROM maintenance_reminders"
                + " WHERE reminder_id = " + rem));
    }

    @Test
    void runNoDeactivatesThePlanAndReuseKeepsOnePlan() throws Exception {
        long cid = plantCustomerWithVehicle(0L);
        long code = plantCode("B", "Labor Reminder Beta");

        mvc.perform(post("/reminders/labor")
                .param("laborCodeId", String.valueOf(code))
                .param("customerId", String.valueOf(cid))
                .param("days", "60")
                .param("miles", "")
                .param("run", "false"))
                .andExpect(status().is3xxRedirection());
        // second run with the same labor type reuses the plan
        mvc.perform(post("/reminders/labor")
                .param("laborCodeId", String.valueOf(code))
                .param("customerId", String.valueOf(cid))
                .param("days", "60")
                .param("miles", "")
                .param("run", "false"))
                .andExpect(status().is3xxRedirection());

        Long plan = scalar("SELECT maintenance_plan_id FROM maintenance_plans"
                + " WHERE name = 'ZLR" + run + "B Labor Reminder Beta'");
        planIds.add(plan);
        assertEquals(1L, scalar("SELECT COUNT(*) FROM maintenance_plans"
                + " WHERE name = 'ZLR" + run + "B Labor Reminder Beta'"),
                "the same labor type reuses one plan");
        assertTrue(scalar("SELECT active FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + plan) == 0L,
                "Run=No deactivates the plan");
        assertEquals(2L, scalar("SELECT COUNT(*) FROM maintenance_reminders"
                + " WHERE maintenance_plan_id = " + plan),
                "each generation adds its instances");
        assertEquals(null, scalar2("SELECT next_due_mileage FROM maintenance_reminders"
                + " WHERE maintenance_plan_id = " + plan),
                "no miles given means no mileage due");
    }

    /** fx-probe-reminders W6: the plan-name lookup that binds a labor
     *  code to its plan must be shop-scoped. A same-named plan living
     *  in ANOTHER shop must never be reused or updated — and the
     *  generation must not fail on it (the create() plan check enforces
     *  shop_id, so an unscoped lookup both corrupts the foreign row
     *  and 400s this shop's generation). */
    @Test
    void laborReminderPlanLookupIsShopScoped() throws Exception {
        long cid = plantCustomerWithVehicle(0L);
        long code = plantCode("C", "Labor Reminder Gamma");
        String name = "ZLR" + run + "C Labor Reminder Gamma";

        // foreign shop's same-named plan, explicit id below any new
        // insert so an unscoped ORDER BY id lookup picks it first
        long foreign = scalar("SELECT COALESCE(MAX(maintenance_plan_id), 0)"
                + " + 1 FROM maintenance_plans");
        exec("INSERT INTO maintenance_plans (maintenance_plan_id, name,"
                + " interval_days, active, shop_id)"
                + " VALUES (?, ?, 15, 1, 999999)", foreign, name);
        planIds.add(foreign);

        mvc.perform(post("/reminders/labor")
                .param("laborCodeId", String.valueOf(code))
                .param("customerId", String.valueOf(cid))
                .param("days", "45")
                .param("run", "true"))
                .andExpect(status().is3xxRedirection());

        // the foreign plan is untouched
        assertEquals(15L, scalar("SELECT interval_days FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + foreign),
                "a foreign shop's same-named plan keeps its interval");
        assertEquals(999999L, scalar("SELECT shop_id FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + foreign));

        // this shop generated against its OWN plan: the instance's plan
        // carries the labor-bound name and the form's interval
        Long rem = scalar("SELECT reminder_id FROM maintenance_reminders"
                + " WHERE customer_id = " + cid);
        Long own = scalar("SELECT maintenance_plan_id FROM maintenance_plans"
                + " WHERE maintenance_plan_id = (SELECT maintenance_plan_id"
                + " FROM maintenance_reminders WHERE reminder_id = " + rem
                + ")");
        planIds.add(own);
        assertEquals(name, scalarStr("SELECT name FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + own));
        assertEquals(45L, scalar("SELECT interval_days FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + own),
                "the shop's own plan carries the form interval");
        assertEquals(1L, scalar("SELECT COUNT(*) FROM maintenance_plans"
                + " WHERE name = '" + name + "' AND shop_id <> 999999"),
                "exactly one plan for this shop");
    }

    /** fx-probe-reminders F7 (create ladder): the asset existence guard
     *  must be existence ONLY — a soft-deleted vehicle keeps working
     *  as a reference (stale form, API caller), the canonical
     *  requireRef shape. The deleted_at filter diverged from it. */
    @Test
    void createAcceptsSoftDeletedVehicleReference() throws Exception {
        long cid = plantCustomerWithVehicle(0L);
        long asset = scalar("SELECT asset_id FROM asset_customer_links"
                + " WHERE customer_id = " + cid);
        String planName = "ZLR" + run + "D F7 Plan";
        exec("INSERT INTO maintenance_plans (name, interval_days, active,"
                + " shop_id) VALUES (?, 30, 1, 363)", planName);
        long plan = scalar("SELECT LAST_INSERT_ID()");
        planIds.add(plan);

        exec("UPDATE assets SET deleted_at = NOW() WHERE asset_id = ?",
                asset);
        mvc.perform(post("/reminders")
                .param("planId", String.valueOf(plan))
                .param("customerId", String.valueOf(cid))
                .param("assetId", String.valueOf(asset)))
                .andExpect(status().is3xxRedirection());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM maintenance_reminders"
                + " WHERE customer_id = " + cid
                + " AND maintenance_plan_id = " + plan));
    }

    /** fx-probe-reminders F7 (labor generation): the customer existence
     *  guard must be existence ONLY — a soft-deleted customer keeps
     *  working as a reference; the deleted_at filter diverged from
     *  the canonical requireRef shape. */
    @Test
    void laborGenerationAcceptsSoftDeletedCustomerReference()
            throws Exception {
        long cid = plantCustomerWithVehicle(0L);
        long code = plantCode("E", "Labor Reminder Epsilon");

        exec("UPDATE customers SET deleted_at = NOW() WHERE customer_id = ?",
                cid);
        mvc.perform(post("/reminders/labor")
                .param("laborCodeId", String.valueOf(code))
                .param("customerId", String.valueOf(cid))
                .param("days", "30")
                .param("run", "true"))
                .andExpect(status().is3xxRedirection());
        assertEquals(1L, scalar("SELECT COUNT(*) FROM maintenance_reminders"
                + " WHERE customer_id = " + cid),
                "the soft-deleted customer still generates its set");
        long plan = scalar("SELECT maintenance_plan_id FROM maintenance_plans"
                + " WHERE name = 'ZLR" + run + "E Labor Reminder Epsilon'");
        planIds.add(plan);
        assertEquals(30L, scalar("SELECT interval_days FROM maintenance_plans"
                + " WHERE maintenance_plan_id = " + plan));
    }

    private Object scalar2(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             java.sql.Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next(), sql);
            long v = rs.getLong(1);
            return rs.wasNull() ? null : v;
        }
    }

    private String scalarStr(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             java.sql.Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next(), sql);
            return rs.getString(1);
        }
    }
}

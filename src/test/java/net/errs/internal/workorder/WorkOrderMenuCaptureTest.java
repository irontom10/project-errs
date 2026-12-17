package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

/**
 * The 2026-12-17 frmWODetail toolbar captures (autos2000 vm/shots/
 * womenu-*.png, nine dropdowns) pinned against the live WO detail
 * menu bar: every captured item renders, wired items carry their
 * ERRS destination, and items without a surface stay inert. Item
 * lists double-verified against corpus str16 56904-57012.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderMenuCaptureTest {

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
    private final List<Long> assetIds = new ArrayList<>();
    private final List<Long> custIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : woIds) {
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (long id : assetIds) {
            exec("DELETE FROM assets WHERE asset_id = ?", id);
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

    private long scalar(String sql) throws Exception {
        try (Connection c = ds.getConnection();
             java.sql.Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next(), sql);
            return rs.getLong(1);
        }
    }

    /** Customer + optional vehicle + WO, matching the legacy
     *  frmWODetail capture fixture (WO 17950 had both). */
    private long[] plant(String tag, boolean withVehicle) throws Exception {
        long cid = customers.create(Map.of(
                "customerKind", "person",
                "firstName", "WOM" + run, "lastName", "MenuCap"));
        custIds.add(cid);
        Long asset = null;
        if (withVehicle) {
            exec("INSERT INTO assets (unit_number, manufacturer, model)"
                    + " VALUES (?, 'WOM', 'WOM')", "WOMVEH" + run + tag);
            asset = scalar("SELECT LAST_INSERT_ID()");
            assetIds.add(asset);
        }
        long wo = engines.engine().workOrders().createWo(
                "WOM" + run + tag, cid, asset, null, null, false,
                "menu capture probe", null, null);
        woIds.add(wo);
        return new long[]{wo, cid, asset == null ? -1 : asset};
    }

    private String detailHtml(long wo) throws Exception {
        return mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    @Test
    void everyCapturedMenuItemRenders() throws Exception {
        long[] fx = plant("1", true);
        String html = detailHtml(fx[0]);
        // File
        assertTrue(html.contains("Exit Autos2000"),
                "the File dropdown must carry the captured exit item");
        // Customers (capture womenu-customers.png, corpus 56940s)
        for (String item : List.of(
                "Edit Customer Information", "Customer History",
                "View Internal Comments", "Set New Customer Reminder",
                "View Current Customer Reminders",
                "View Previous Recommendations", "View Appointments",
                "Add Appointment")) {
            assertTrue(html.contains(item),
                    "the Customers dropdown must render: " + item);
        }
        // Vehicle (womenu-vehicle.png)
        assertTrue(html.contains("Edit Vehicle Information"));
        assertTrue(html.contains("Print Vehicle History"));
        // Canned Jobs (womenu-cannedjobs.png)
        for (String item : List.of("Use a Canned Job",
                "Find a Canned Job", "Save This WO as a Canned Job")) {
            assertTrue(html.contains(item),
                    "the Canned Jobs dropdown must render: " + item);
        }
        // Labor (womenu-labor.png)
        for (String item : List.of("Find Labor Type",
                "Labor Type Quick List", "Labor Blow-up",
                "Labor Print Order")) {
            assertTrue(html.contains(item),
                    "the Labor dropdown must render: " + item);
        }
        // Parts (womenu-parts.png)
        for (String item : List.of("Find Part", "Find Tire",
                "View Parts Quick List", "Parts Blow Up",
                "Parts Print Order", "Search Parts Catalogue")) {
            assertTrue(html.contains(item),
                    "the Parts dropdown must render: " + item);
        }
        // Work Order (womenu-workorder.png)
        for (String item : List.of("Edit Work Order",
                "Estimate Revisions", "Payments", "Apply Shop Charge",
                "Run Spell Check", "Add New Work Order",
                "View Gross and Net Profit", "Check AP Transactions",
                "Email Work Order", "Print Mechanic Work Sheet")) {
            assertTrue(html.contains(item),
                    "the Work Order dropdown must render: " + item);
        }
        // Interfaces (womenu-interfaces.png, corpus 56966-56975)
        for (String item : List.of("Import from AllData",
                "Import from RealTime", "Import from WorldPac",
                "Import from Triad", "Import from Quick Quote")) {
            assertTrue(html.contains(item),
                    "the Interfaces dropdown must render: " + item);
        }
        // System (womenu-system.png)
        assertTrue(html.contains("Calculator"));
        assertTrue(html.contains("Internal Reminders"));
    }

    @Test
    void wiredItemsCarryTheirErrsDestinations() throws Exception {
        long[] fx = plant("2", true);
        long wo = fx[0], cid = fx[1], asset = fx[2];
        String html = detailHtml(wo);
        assertTrue(html.contains("href=\"/logout\""),
                "Exit Autos2000 leaves the session (File menu parity)");
        assertTrue(html.contains("href=\"/customers/" + cid + "\""),
                "Edit Customer Information opens the customer record");
        assertTrue(html.contains(
                        "/reports/view/cust-history?customerId=" + cid),
                "Customer History opens the customer history report");
        assertTrue(html.contains(
                        "/reminders/new?customerId=" + cid),
                "Set New Customer Reminder pre-picks this customer");
        assertTrue(html.contains(
                        "/appointments?customerId=" + cid),
                "View Appointments scopes to this customer");
        assertTrue(html.contains("href=\"#wo-prevrecs\""),
                "View Previous Recommendations anchors the recs pane");
        assertTrue(html.contains("href=\"/vehicles/" + asset + "\""),
                "Edit Vehicle Information opens the vehicle record");
        assertTrue(html.contains(
                        "/reports/print/vehicle-history?asset=" + asset),
                "Print Vehicle History opens the vehicle history");
        assertTrue(html.contains("href=\"/canned/list\""),
                "Find a Canned Job opens the canned library");
        assertTrue(html.contains("href=\"/canned/new\""),
                "Save This WO as a Canned Job opens the canned form");
        assertTrue(html.contains("href=\"/labor\""),
                "Find Labor Type opens the labor codes");
        assertTrue(html.contains("/reports/view/labor-type-list"),
                "Labor Type Quick List opens the type list report");
        assertTrue(html.contains("/workorders/" + wo + "/labor"),
                "Labor Blow-up opens the expanded labor window");
        assertTrue(html.contains(
                        "/workorders/" + wo + "/print-order?kind=labor"),
                "Labor Print Order opens the labor print order");
        assertTrue(html.contains("href=\"/parts?tires=on\""),
                "Find Tire opens the tire-filtered parts search");
        assertTrue(html.contains("/workorders/" + wo + "/parts"),
                "Parts Blow Up opens the expanded parts window");
        // Thymeleaf fills {id} from the path-segment parameter and
        // emits no query string when no other parameter remains.
        assertTrue(html.contains(
                        "href=\"/workorders/" + wo + "/print-order\""),
                "Parts Print Order opens the parts print order");
    }

    @Test
    void vehicleItemsStayInertWithoutAVehicle() throws Exception {
        long[] fx = plant("3", false);
        String html = detailHtml(fx[0]);
        assertEquals(2, countMatches(
                        html, "class=\"off\"[^>]*>(Edit Vehicle"
                        + " Information|Print Vehicle History)"),
                "a vehicle-less WO renders both Vehicle menu items"
                        + " inert, not linked");
        assertTrue(!html.contains("href=\"/vehicles/"),
                "no vehicle link may render for a vehicle-less WO");
    }

    @Test
    void thirdPartyInterfacesStayInert() throws Exception {
        long[] fx = plant("4", true);
        String html = detailHtml(fx[0]);
        assertEquals(5, countMatches(html,
                        "Import from (AllData|RealTime|WorldPac|Triad|Quick Quote)"),
                "all five captured interface items render");
        assertEquals(5, countMatches(html,
                        "class=\"off\"[^>]*title=\"Third-party"),
                "each is an inert span with the third-party tooltip");
    }

    @Test
    void toolbarBandCarriesTheCapturedShortCaptions() throws Exception {
        long[] fx = plant("5", true);
        String html = detailHtml(fx[0]);
        assertTrue(html.contains("<span class=\"cap\">History</span>"),
                "the globe button caption is the legacy short form");
        assertTrue(html.contains("<span class=\"cap\">Veh Hist</span>"),
                "the car button caption is the legacy short form");
    }

    private static int countMatches(String html, String regex) {
        var m = java.util.regex.Pattern.compile(regex)
                .matcher(html);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }
}
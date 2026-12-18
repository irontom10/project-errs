package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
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

/** fx-wo-complaint-hrs-routing render proofs on the WO detail:
 *  (1) the routed engine-hour reading shows in its real home (the
 *  hours band) once work_orders.engine_hours_in carries it — the
 *  legacy shop typed the reading into the Problem memo (capture
 *  vm/shots/wo-vehicle-problems-hrs.png) and the import routes bare
 *  readings there; (2) the frmWOProblem trio (read-only complaint box
 *  + edit box + Save) stays on the page with the complaint routed
 *  away, and (3) a WO without readings renders no empty band.
 *  Fixtures are planted per-test against the shared dev database and
 *  removed in cleanup. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WoComplaintHrsRenderTest {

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

    private long plantWo(String number) throws Exception {
        long cid = customers.create(java.util.Map.of(
                "customerKind", "person",
                "firstName", "WOR" + run, "lastName", "HrsBand"));
        custIds.add(cid);
        exec("INSERT INTO assets (unit_number, manufacturer, model)"
                + " VALUES (?, 'WOR', 'WOR')", "WORVEH" + run + number);
        long asset = scalar("SELECT LAST_INSERT_ID()");
        assetIds.add(asset);
        long wo = engines.engine().workOrders().createWo(
                number, cid, asset, null, null, false, null, null, null);
        woIds.add(wo);
        return wo;
    }

    private String render(long wo) throws Exception {
        return mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
    }

    @Test
    void routedReadingShowsInTheHoursBand() throws Exception {
        long wo = plantWo("WORHRS" + run);
        // the routed state AutosImport / the backfill produce: the
        // bare memo left the complaint empty and the reading landed
        // on engine_hours_in (WO 18386 'HRS:4443.33').
        exec("UPDATE work_orders SET complaint = NULL,"
                + " engine_hours_in = 4443.33 WHERE work_order_id = ?", wo);

        String html = render(wo);
        assertTrue(html.contains("Engine Hours"),
                "the hours band renders once a reading is routed");
        assertTrue(html.contains("4,443.33"),
                "the routed reading shows in its real home");
        // frmWOProblem parity trio: read-only box + edit box + Save.
        assertTrue(html.contains("a2k-problbox"),
                "the read-only complaint box stays");
        assertTrue(html.contains("wo-complaint-input"),
                "the complaint edit box stays");
        assertTrue(html.contains(">Save</button>"),
                "the complaint Save stays");
    }

    @Test
    void noReadingMeansNoEmptyBand() throws Exception {
        long wo = plantWo("WORNO" + run);
        String html = render(wo);
        assertFalse(html.contains("Engine Hours"),
                "a WO without readings renders no empty hours band");
    }
}
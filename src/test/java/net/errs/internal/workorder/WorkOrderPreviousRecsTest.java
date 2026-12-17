package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

/** Round-8 parity D: legacy frmRecSub opened from frmWODetail
 *  (~sq_cfrmWODetail~sq_cfrmRecSub, objects tsv 1938) is the "Previous
 *  Recommendations" list (corpus 26521): SELECT WorkorderID,
 *  Recomandation FROM tblWorkorders WHERE VehicleID = the WO's
 *  vehicle. The ERRS equivalent lists the same vehicle's other work
 *  orders that carry a recommendation note. Fixtures are planted
 *  per-test and removed in cleanup. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderPreviousRecsTest {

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

    /** Customer + vehicle + WO with a recommendation note; the asset
     *  is shared by all WOs of one test (legacy keys on VehicleID). */
    private long plantWo(String tag, String rec, long asset) throws Exception {
        long cid = customers.create(Map.of(
                "customerKind", "person",
                "firstName", "WOP" + run, "lastName", "RecSub"));
        custIds.add(cid);
        long wo = engines.engine().workOrders().createWo(
                "WOP" + run + tag, cid, asset, null, null, false,
                "previous recommendations probe", null, null);
        woIds.add(wo);
        if (rec != null) {
            exec("UPDATE work_orders SET recommendations = ?"
                    + " WHERE work_order_id = ?", rec, wo);
        }
        return wo;
    }

    private long plantAsset() throws Exception {
        exec("INSERT INTO assets (unit_number, manufacturer, model)"
                + " VALUES (?, 'WOP', 'WOP')", "WOPVEH" + run);
        long asset = scalar("SELECT LAST_INSERT_ID()");
        assetIds.add(asset);
        return asset;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> previousRecs(long wo)
            throws Exception {
        var result = mvc.perform(get("/workorders/" + wo))
                .andExpect(status().isOk()).andReturn();
        Object attr = result.getModelAndView().getModel()
                .get("previousRecs");
        assertNotNull(attr,
                "the WO detail model carries previousRecs (frmRecSub)");
        return (List<Map<String, Object>>) attr;
    }

    @Test
    void priorWosOfTheSameVehicleAreListed() throws Exception {
        long asset = plantAsset();
        long own = plantWo("1", "WOPREC" + run + "ONE", asset);
        plantWo("2", "WOPREC" + run + "TWO", asset);
        plantWo("3", null, asset);

        List<Map<String, Object>> recs = previousRecs(own);
        assertEquals(1, recs.size(),
                "only the prior WO with a note lists, own WO excluded");
        assertEquals("WOP" + run + "2", recs.get(0).get("number"));
        assertEquals("WOPREC" + run + "TWO",
                recs.get(0).get("recommendations"));

        String html = mvc.perform(get("/workorders/" + own))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("Previous Recommendations"),
                "the frmRecSub section renders on the WO detail");
        assertTrue(html.contains("WOPREC" + run + "TWO"),
                "the prior recommendation text renders");
    }

    @Test
    void symmetryFromThePriorSide() throws Exception {
        long asset = plantAsset();
        long own = plantWo("1", "WOPREC" + run + "ONE", asset);
        long prev = plantWo("2", "WOPREC" + run + "TWO", asset);

        List<Map<String, Object>> recs = previousRecs(prev);
        assertEquals(1, recs.size());
        assertEquals("WOP" + run + "1", recs.get(0).get("number"));
    }
}

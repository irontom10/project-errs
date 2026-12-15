package net.errs.internal.vehicle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Vehicle Search runs on the shared list grid in both modes (global
 *  and per-customer): 200 + grid model shape + filter, range, scope and
 *  sort assertions (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class VehicleGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    VehicleService vehicles;
    @Autowired
    javax.sql.DataSource ds;

    private long asset(String run, String unit) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO assets (asset_kind, unit_number,"
                     + " manufacturer, model, model_year)"
                     + " VALUES ('vehicle', ?, 'Grid Veh Make',"
                     + " 'Grid Veh Model', 1990)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, unit);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long anyCustomer() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT customer_id FROM customers"
                     + " WHERE deleted_at IS NULL ORDER BY customer_id LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void titlesUseBusinessIdentifiersNotInternalKeys() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long asset = asset(run, "GVU-" + run);
        long cid = anyCustomer();
        String detail = mvc.perform(get("/vehicles/" + asset))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(detail.contains("<title>Vehicle GVU-" + run + "</title>"),
                "the vehicle title uses the unit number, not the PK");
        assertTrue(!detail.contains("<title>Vehicle " + asset + "</title>"),
                "the raw asset id must not leak into the title");
        String scoped = mvc.perform(
                get("/customers/{id}/vehicles", cid))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(scoped.contains("Vehicles of customer "),
                "the per-customer title names the customer");
        assertTrue(!scoped.contains("Vehicles of customer " + cid
                + "</title>"),
                "the raw customer id must not leak into the title");
    }

    @Test
    void pagesRenderTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/vehicles"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        var model = res.getModelAndView().getModel();
        assertEquals(6, ((java.util.List<?>) model.get("columns")).size(),
                "six grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));

        long cid = anyCustomer();
        MvcResult scoped = mvc.perform(
                get("/customers/{id}/vehicles", cid))
                .andExpect(status().isOk()).andReturn();
        assertTrue(scoped.getResponse().getContentAsString()
                .contains("data-live-list"),
                "the per-customer list must opt into live filtering");
    }

    @Test
    void filtersRangesScopesAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long assetA = asset(run, "Grid Veh A" + run);
        asset(run, "Grid Veh B" + run);
        long cid = anyCustomer();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO asset_customer_links (asset_id,"
                     + " customer_id, relationship_kind)"
                     + " VALUES (?, ?, 'owner')")) {
            ps.setLong(1, assetA);
            ps.setLong(2, cid);
            ps.executeUpdate();
        }

        var filtered = vehicles.gridPage(null, 1, 500,
                Map.of("f_unit", "Grid Veh A" + run));
        assertEquals(1, filtered.total(),
                "the unit filter must match the fixture literally");

        var q = vehicles.gridPage(null, 1, 500,
                Map.of("q", "Grid Veh A" + run));
        assertEquals(1, q.total(),
                "the general search must match the fixture");

        var ranged = vehicles.gridPage(null, 1, 500,
                Map.of("f_unit", "Grid Veh", "f_yearMin", "1990",
                        "f_yearMax", "1990"));
        assertTrue(ranged.total() >= 2,
                "the inclusive year range must contain the fixtures");

        var scoped = vehicles.gridPage(cid, 1, 500,
                Map.of("f_unit", "Grid Veh A" + run));
        assertEquals(1, scoped.total(),
                "the linked fixture must appear in the customer scope");
        var unlinked = vehicles.gridPage(cid, 1, 500,
                Map.of("f_unit", "Grid Veh B" + run));
        assertEquals(0, unlinked.total(),
                "an unlinked fixture must stay out of the customer scope");

        var asc = vehicles.gridPage(null, 1, 500,
                Map.of("f_unit", "Grid Veh", "order", "unit:asc"));
        assertTrue(asc.items().get(0).unit().startsWith("Grid Veh A"),
                "unit:asc must sort the fixtures A before B");
        var desc = vehicles.gridPage(null, 1, 500,
                Map.of("f_unit", "Grid Veh", "order", "unit:desc"));
        assertTrue(desc.items().get(0).unit().startsWith("Grid Veh B"),
                "unit:desc must sort the fixtures B before A");
    }
}

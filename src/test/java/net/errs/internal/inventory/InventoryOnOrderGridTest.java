package net.errs.internal.inventory;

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

/** Inventory On-Order runs on the shared list grid: 200 + grid model
 *  shape + filter, range and sort assertions over the standing
 *  at/over-reorder-point predicate (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class InventoryOnOrderGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    InventoryService inventory;
    @Autowired
    javax.sql.DataSource ds;

    private void stockPart(String run, String suffix) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description,"
                     + " reorder_quantity, stock_item)"
                     + " VALUES (?, ?, 5, TRUE)")) {
            ps.setString(1, "Grid OO " + suffix + run);
            ps.setString(2, "Grid on-order fixture " + suffix + run);
            ps.executeUpdate();
        }
    }

    private void deleteParts(String run) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM parts WHERE part_number LIKE"
                     + " CONCAT('Grid OO %', ?)")) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/inventory/on-order"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Re-Order Quantity"),
                "the legacy statusbar binding must survive the port");
        assertTrue(html.contains("Pat"),
                "the legacy Pat Detail toolbar button must survive");
        var model = res.getModelAndView().getModel();
        assertEquals(8, ((java.util.List<?>) model.get("columns")).size(),
                "eight grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void standingPredicateFiltersRangesAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        stockPart(run, "A");
        stockPart(run, "B");
        try {
            // Standing predicate: only stock items at/over reorder.
            var all = inventory.onOrderPage(1, 500, Map.of());
            assertTrue(all.total() >= 2,
                    "the fixtures join the standing on-order list");
            assertTrue(all.items().stream().anyMatch(r ->
                    r.partNumber().startsWith("Grid OO ")),
                    "fixtures appear in the unfiltered grid");

            var q = inventory.onOrderPage(1, 500,
                    Map.of("q", "Grid OO "));
            assertEquals(2, q.total(),
                    "the general search must match both fixtures");

            var filtered = inventory.onOrderPage(1, 500,
                    Map.of("f_partNumber", "Grid OO A" + run));
            assertEquals(1, filtered.total(),
                    "the part filter must match the fixture literally");

            var ranged = inventory.onOrderPage(1, 500,
                    Map.of("f_partNumber", "Grid OO",
                            "f_onOrderMin", "5", "f_onOrderMax", "5"));
            assertTrue(ranged.total() >= 2,
                    "the inclusive reorder range must contain fixtures");
            var missed = inventory.onOrderPage(1, 500,
                    Map.of("f_partNumber", "Grid OO",
                            "f_onOrderMin", "1000000"));
            assertEquals(0, missed.total(),
                    "a min above every reorder quantity drops all out");

            var asc = inventory.onOrderPage(1, 500,
                    Map.of("f_partNumber", "Grid OO",
                            "order", "partNumber:asc"));
            assertTrue(asc.items().get(0).partNumber()
                    .startsWith("Grid OO A"),
                    "partNumber:asc must sort the fixtures A before B");
            var desc = inventory.onOrderPage(1, 500,
                    Map.of("f_partNumber", "Grid OO",
                            "order", "partNumber:desc"));
            assertTrue(desc.items().get(0).partNumber()
                    .startsWith("Grid OO B"),
                    "partNumber:desc must sort the fixtures B before A");
        } finally {
            deleteParts(run);
        }
    }
}
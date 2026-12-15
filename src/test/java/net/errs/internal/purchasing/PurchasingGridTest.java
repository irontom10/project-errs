package net.errs.internal.purchasing;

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

/** Purchase Orders runs on the shared list grid: 200 + grid model
 *  shape + bucket, search, range, date and sort assertions (campaign:
 *  unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PurchasingGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    PurchasingService purchasing;
    @Autowired
    javax.sql.DataSource ds;

    private long vendorId() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MIN(vendor_id) FROM vendors");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long po(String run, String suffix, String status,
                    String ordered) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO purchase_orders (shop_id, vendor_id,"
                     + " purchase_order_number, status, ordered_at,"
                     + " expected_at, notes) VALUES (363, ?, ?, ?,"
                     + " ?, '2024-07-01', 'grid fixture')")) {
            ps.setLong(1, vendorId());
            ps.setString(2, "Grid PO " + suffix + run);
            ps.setString(3, status);
            ps.setString(4, ordered);
            ps.executeUpdate();
            try (ResultSet keys =
                     c.prepareStatement("SELECT LAST_INSERT_ID()")
                     .executeQuery()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void line(long poId, String qty, String cost) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO purchase_order_lines (purchase_order_id,"
                     + " line_number, description, quantity_ordered,"
                     + " unit_cost) VALUES (?, 1, 'grid fixture line',"
                     + " ?, ?)")) {
            ps.setLong(1, poId);
            ps.setString(2, qty);
            ps.setString(3, cost);
            ps.executeUpdate();
        }
    }

    private void cleanup(String run) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE pol FROM purchase_order_lines pol"
                     + " JOIN purchase_orders po"
                     + " ON po.purchase_order_id = pol.purchase_order_id"
                     + " WHERE po.purchase_order_number LIKE"
                     + " CONCAT('Grid PO %', ?)")) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM purchase_orders WHERE"
                     + " purchase_order_number LIKE CONCAT('Grid PO %', ?)")) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/purchasing"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("New Purchase Order"),
                "the legacy create action must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(6, ((java.util.List<?>) model.get("columns")).size(),
                "six grid columns are defined");
        assertEquals("number:desc",
                ((net.errs.common.web.ListGrid.Sort) model.get("sort"))
                        .value(),
                "the PO list must open newest-first");
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void bucketsSearchesRangesDatesAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long poA = po(run, "A", "ordered", "2024-06-15 10:00:00");
        po(run, "B", "cancelled", null);
        line(poA, "2", "1.50");
        try {
            var filtered = purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO A" + run));
            assertEquals(1, filtered.total(),
                    "the PO number filter must match the fixture literally");
            assertEquals("Grid PO A" + run, filtered.items().get(0).number());
            assertEquals(0, java.math.BigDecimal.ZERO.compareTo(
                    filtered.items().get(0).total()
                            .subtract(new java.math.BigDecimal("3.00"))),
                    "the fixture total must be 2 x 1.50");

            var q = purchasing.gridPage(null, 1, 500,
                    Map.of("q", "Grid PO A" + run));
            assertEquals(1, q.total(),
                    "the general search must match the fixture");

            // Legacy bucket scopes (open/received/closed).
            assertEquals(1, purchasing.gridPage("open", 1, 500,
                    Map.of("f_number", "Grid PO A" + run)).total(),
                    "an ordered PO belongs to the open bucket");
            assertEquals(0, purchasing.gridPage("closed", 1, 500,
                    Map.of("f_number", "Grid PO A" + run)).total(),
                    "an ordered PO must stay out of the closed bucket");
            assertEquals(1, purchasing.gridPage("closed", 1, 500,
                    Map.of("f_number", "Grid PO B" + run)).total(),
                    "a cancelled PO belongs to the closed bucket");

            // Inclusive total range.
            assertEquals(1, purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO A" + run,
                            "f_totalMin", "3", "f_totalMax", "3")).total(),
                    "the inclusive total range must contain the fixture");
            assertEquals(0, purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO A" + run,
                            "f_totalMin", "1000000")).total(),
                    "a total below the minimum must drop out");

            // Date range includes the ending day.
            assertEquals(1, purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO A" + run,
                            "f_orderedMin", "2024-06-15",
                            "f_orderedMax", "2024-06-15")).total(),
                    "the ordered date range must include the end day");
            assertEquals(0, purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO A" + run,
                            "f_orderedMin", "2024-06-16")).total(),
                    "a day after the order date must drop out");

            var asc = purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO",
                            "order", "number:asc"));
            assertTrue(asc.items().get(0).number().startsWith("Grid PO A"),
                    "number:asc must sort the fixtures A before B");
            var desc = purchasing.gridPage(null, 1, 500,
                    Map.of("f_number", "Grid PO",
                            "order", "number:desc"));
            assertTrue(desc.items().get(0).number().startsWith("Grid PO B"),
                    "number:desc must sort the fixtures B before A");
        } finally {
            cleanup(run);
        }
    }
}
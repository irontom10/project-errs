package net.errs.internal.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Backorder ("Parts Currently On Order", legacy
 *  frmInventoryPartsBackorder) and worth ("Current Inventory Worth",
 *  legacy frmInventoryWorth) run on the shared list grid: standing
 *  predicates, filters, letter range, vendor filter, footer totals
 *  and the API surfaces. Fixtures are cleaned up in finally blocks —
 *  the shared disposable DB persists across runs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class InventoryBackorderWorthGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    InventoryService inventory;
    @Autowired
    javax.sql.DataSource ds;

    private long partId(String number, String description,
                        Integer reorderQuantity, boolean stock)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description,"
                     + " reorder_quantity, stock_item)"
                     + " VALUES (?, ?, ?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, description);
            if (reorderQuantity == null) {
                ps.setNull(3, java.sql.Types.INTEGER);
            } else {
                ps.setInt(3, reorderQuantity);
            }
            ps.setBoolean(4, stock);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long shopLocationId() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT stock_location_id FROM stock_locations"
                     + " WHERE shop_id = 363 ORDER BY stock_location_id"
                     + " LIMIT 1");
             var rs = ps.executeQuery()) {
            assertTrue(rs.next(), "the served shop needs a location");
            return rs.getLong(1);
        }
    }

    private long priceLevelA() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT price_level_id FROM price_levels"
                     + " WHERE shop_id = 363 AND code = 'A'");
             var rs = ps.executeQuery()) {
            assertTrue(rs.next(), "the served shop needs price level A");
            return rs.getLong(1);
        }
    }

    private void deleteFixture(String run) throws Exception {
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE m FROM inventory_movements m"
                    + " JOIN parts p ON p.part_id = m.part_id"
                    + " WHERE p.part_number LIKE CONCAT('BW %', ?)")) {
                ps.setString(1, run);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE pp FROM part_prices pp"
                    + " JOIN parts p ON p.part_id = pp.part_id"
                    + " WHERE p.part_number LIKE CONCAT('BW %', ?)")) {
                ps.setString(1, run);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE vp FROM vendor_parts vp"
                    + " JOIN parts p ON p.part_id = vp.part_id"
                    + " WHERE p.part_number LIKE CONCAT('BW %', ?)")) {
                ps.setString(1, run);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM vendors WHERE vendor_code = ?")) {
                ps.setString(1, "BW V " + run);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM parts WHERE part_number LIKE"
                    + " CONCAT('BW %', ?)")) {
                ps.setString(1, run);
                ps.executeUpdate();
            }
        }
    }

    // ---- Backorder -------------------------------------------------

    @Test
    void backorderPageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/inventory/backorder"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("Parts Currently On Order"),
                "the legacy report title must survive the port");
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Grand Total"),
                "the legacy GroupFooter Sum([Total]) must survive");
        var model = res.getModelAndView().getModel();
        assertEquals(7, ((List<?>) model.get("columns")).size(),
                "seven grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
        assertTrue(model.containsKey("vendors"));
    }

    @Test
    void backorderStandingPredicateFiltersAndTotals() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long atPoint = partId("BW BO " + run, "backorder fixture",
                    5, true);
            partId("BW NORQ " + run, "no reorder quantity", null, true);
            partId("BW NONSTOCK " + run, "non-stock", 5, false);
            // Standing predicate: stock items with reorder_quantity >= 1.
            var all = inventory.backorderPage(1, 500, Map.of());
            assertTrue(all.page().items().stream()
                    .anyMatch(r -> r.partId() == atPoint),
                    "the at-reorder-point fixture joins the list");
            assertTrue(all.page().items().stream()
                    .noneMatch(r -> r.partNumber().startsWith("BW NORQ")
                            || r.partNumber().startsWith("BW NONSTOCK")),
                    "parts without a reorder quantity or non-stock are out");
            // q filter + letter range (legacy txtPartsLetter Between).
            var q = inventory.backorderPage(1, 500,
                    Map.of("q", "BW BO " + run));
            assertEquals(1, q.page().total(),
                    "the general search must match the fixture");
            var ranged = inventory.backorderPage(1, 500,
                    Map.of("letterBegin", "BW BO",
                            "letterEnd", "BW BO" + run + "~"));
            assertEquals(1, ranged.page().total(),
                    "the letter range must contain the fixture");
            var missed = inventory.backorderPage(1, 500,
                    Map.of("letterBegin", "ZZZ"));
            assertEquals(0, missed.page().total(),
                    "a range above every part number drops all out");
            // Vendor filter (legacy cboVendor).
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO vendors (vendor_code, name)"
                         + " VALUES (?, ?)",
                         java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, "BW V " + run);
                ps.setString(2, "Backorder Vendor " + run);
                ps.executeUpdate();
                try (var keys = ps.getGeneratedKeys()) {
                    keys.next();
                    long vendorId = keys.getLong(1);
                    try (PreparedStatement vp = c.prepareStatement(
                            "INSERT INTO vendor_parts (vendor_id,"
                            + " part_id, last_unit_cost, updated_at)"
                            + " VALUES (?, ?, 2.50, NOW())")) {
                        vp.setLong(1, vendorId);
                        vp.setLong(2, atPoint);
                        vp.executeUpdate();
                    }
                    var byVendor = inventory.backorderPage(1, 500,
                            Map.of("vendor",
                                    String.valueOf(vendorId)));
                    assertEquals(1, byVendor.page().total(),
                            "the vendor filter must match the linked part");
                    var row = byVendor.page().items().get(0);
                    assertEquals("Backorder Vendor " + run,
                            row.vendorName(),
                            "the vendor name must render from vendor_parts");
                    // Unit cost falls back to vendor_parts.last_unit_cost
                    // (no movement cost); total = RQ x cost.
                    assertEquals(0, new BigDecimal("2.50")
                            .compareTo(row.unitCost()));
                    assertEquals(0, new BigDecimal("12.50")
                            .compareTo(row.totalCost()));
                    assertEquals(0, new BigDecimal("12.50")
                            .compareTo(byVendor.totalCost()),
                            "the grand total sums Total Cost");
                }
            }
        } finally {
            deleteFixture(run);
        }
    }

    // ---- Worth -----------------------------------------------------

    @Test
    void worthPageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/inventory/worth"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("Current Inventory Worth"),
                "the legacy form title must survive the port");
        assertTrue(html.contains("Wholesale Value"));
        assertTrue(html.contains("Retail Value"));
        assertTrue(html.contains("Net Value"));
        var model = res.getModelAndView().getModel();
        assertEquals(8, ((List<?>) model.get("columns")).size(),
                "eight grid columns are defined");
        assertTrue(model.containsKey("wholesaleTotal"));
        assertTrue(model.containsKey("retailTotal"));
        assertTrue(model.containsKey("netTotal"));
    }

    @Test
    void worthPredicateValuesAndTotals() throws Exception {
        String run = String.valueOf(System.nanoTime());
        try {
            long loc = shopLocationId();
            long levelA = priceLevelA();
            long stocked = partId("BW W " + run, "worth fixture",
                    null, true);
            partId("BW EMPTY " + run, "zero on hand", null, true);
            // One receipt of 5 units at cost 2.00; retail A = 10.00.
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO inventory_movements (part_id,"
                         + " stock_location_id, quantity_change,"
                         + " movement_kind, unit_cost, reference)"
                         + " VALUES (?, ?, 5, 'receipt', 2.00, ?)")) {
                ps.setLong(1, stocked);
                ps.setLong(2, loc);
                ps.setString(3, "BW " + run);
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "INSERT INTO part_prices (part_id,"
                         + " price_level_id, unit_price)"
                         + " VALUES (?, ?, 10.00)")) {
                ps.setLong(1, stocked);
                ps.setLong(2, levelA);
                ps.executeUpdate();
            }
            // Standing predicate: stock items with derived on hand <> 0.
            var all = inventory.worthPage(1, 500,
                    Map.of("q", "BW W " + run));
            assertEquals(1, all.page().total(),
                    "only the fixture with stock on hand joins");
            var row = all.page().items().get(0);
            assertEquals(0, new BigDecimal("5").compareTo(row.onHand()));
            assertEquals(0, new BigDecimal("2.00")
                    .compareTo(row.unitCost()));
            assertEquals(0, new BigDecimal("10.00")
                    .compareTo(row.retailPrice()));
            assertEquals(0, new BigDecimal("10.00")
                    .compareTo(row.wholesaleValue()),
                    "wholesale value = on hand x latest cost");
            assertEquals(0, new BigDecimal("50.00")
                    .compareTo(row.retailValue()),
                    "retail value = on hand x price level A");
            assertEquals(0, new BigDecimal("40.00")
                    .compareTo(row.netValue()),
                    "net value = retail - wholesale");
            assertEquals(0, new BigDecimal("10.00")
                    .compareTo(all.wholesaleTotal()));
            assertEquals(0, new BigDecimal("50.00")
                    .compareTo(all.retailTotal()));
            assertEquals(0, new BigDecimal("40.00")
                    .compareTo(all.netTotal()),
                    "net total = retail total - wholesale total");
            // The zero-stock fixture stays out even when searched.
            var empty = inventory.worthPage(1, 500,
                    Map.of("q", "BW EMPTY " + run));
            assertEquals(0, empty.page().total(),
                    "on-hand zero parts never join the worth list");
        } finally {
            deleteFixture(run);
        }
    }

    // ---- API surfaces ----------------------------------------------

    @Test
    void apiEndpointsServeBothLists() throws Exception {
        mvc.perform(get("/api/v1/inventory/backorder"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").exists())
                .andExpect(jsonPath("$.totalCost").exists());
        mvc.perform(get("/api/v1/inventory/worth"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").exists())
                .andExpect(jsonPath("$.wholesaleTotal").exists())
                .andExpect(jsonPath("$.retailTotal").exists())
                .andExpect(jsonPath("$.netTotal").exists());
    }
}

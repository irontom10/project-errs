package net.errs.engine;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers
        .jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers
        .status;

import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.GlobalExceptionHandler;
import net.errs.common.web.ShopContext;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import net.errs.engine.workorder.WoCalculator.TaxPolicy;
import net.errs.internal.inventory.InventoryService;
import net.errs.internal.inventory.InventoryApiController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Inventory module integration tests: adjustments go through the engine
 * InventoryService under REJECT policy; a rejected adjustment rolls
 * back leaving no movement; valuation and low-stock lists read derived
 * balances.
 */
class EngineInventoryTest {

    private final TestEnv.Env env = TestEnv.newEnv(
            NegativePolicy.REJECT, TaxPolicy.ON_GROSS);
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final InventoryService inventory = new InventoryService(ds,
            new EngineHolder(ds, shop, new StandardEnvironment(),
                    "REJECT", "ON_GROSS"), shop);
    private final ObjectMapper json = new ObjectMapper();

    private MockMvc api() {
        return MockMvcBuilders
                .standaloneSetup(new InventoryApiController(inventory))
                .setControllerAdvice(new GlobalExceptionHandler(
                        new NavRegistry(List.of()), shop))
                .build();
    }

    private String partNumber(long partId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT part_number FROM parts WHERE part_id = ?",
                    rs -> rs.getString(1), partId);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long movementCount(long partId) {
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM inventory_movements"
                    + " WHERE part_id = ?", rs -> rs.getLong(1), partId);
            return n == null ? 0 : n;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void adjustmentHappyPathWritesEngineMovement() throws Exception {
        MockMvc mvc = api();
        long part = env.handles().partStockId();
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", part,
                                "delta", new BigDecimal("5"),
                                "reason", "count correction"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newOnHand").value(5));
        Assertions.assertEquals(1, movementCount(part));
        mvc.perform(get("/api/v1/inventory/onhand")
                        .param("q", partNumber(part)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].onHand").value(5.0));
        mvc.perform(get("/api/v1/inventory/movements")
                        .param("q", partNumber(part)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].movementKind")
                        .value("adjustment"));
    }

    @Test
    void rejectedAdjustmentRollsBackLeavingNoMovement() throws Exception {
        MockMvc mvc = api();
        long part = env.handles().partStockId();
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", part, "delta", "2"))))
                .andExpect(status().isOk());
        long before = movementCount(part);
        // on hand 2; taking 10 would go negative -> REJECT policy
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", part, "delta", "-10"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation"));
        Assertions.assertEquals(before, movementCount(part),
                "failed adjustment must leave no movement row");
        mvc.perform(get("/api/v1/inventory/onhand")
                        .param("q", partNumber(part)))
                .andExpect(jsonPath("$.items[0].onHand").value(2.0));
    }

    @Test
    void missingPartOnAdjustmentRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep confirmation: the adjustment edge
        // validates the part ref ("unknown or non-stock part id")
        // before the engine INSERT — a nonexistent partId is
        // Validation 400, never the raw FK 500 (fk_inv_move_part).
        MockMvc mvc = api();
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", 999999999L, "delta", "1",
                                "reason", "fk sweep"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation"));
        Assertions.assertEquals(0, movementCount(999999999L),
                "rejected adjustment must leave no movement row");
    }

    @Test
    void zeroDeltaIs400() throws Exception {
        MockMvc mvc = api();
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", env.handles().partStockId(),
                                "delta", "0"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void oversizeDeltaIs400() throws Exception {
        // quantity_change DECIMAL(18,4): overflow is a Validation
        // (QA F4 entry width), never a database Invariant.
        MockMvc mvc = api();
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", env.handles().partStockId(),
                                "delta", new BigDecimal("1e30")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation"));
    }

    @Test
    void pageCountMatchesPartLocationRowsAndClampsPage() throws Exception {
        long part = env.handles().partStockId();
        long second;
        try (Connection c = ds.getConnection()) {
            second = EngineDb.insertReturnKey(c,
                    "INSERT INTO stock_locations (shop_id, code, description)"
                    + " VALUES (?, ?, 'second test location')",
                    env.handles().shopId(), "SECOND-" + part);
        }
        String q = partNumber(part);
        var first = inventory.onHand(q, null, 1, 1);
        var last = inventory.onHand(q, null, 9999, 1);
        Assertions.assertEquals(2, first.total());
        Assertions.assertEquals(2, first.pages());
        Assertions.assertEquals(1, first.items().size());
        Assertions.assertEquals(2, last.page());
        Assertions.assertEquals(1, last.items().size());
        Assertions.assertNotEquals(first.items().get(0).stockLocationId(),
                last.items().get(0).stockLocationId());
        var filtered = inventory.onHand(q, second, 1, 50);
        Assertions.assertEquals(1, filtered.total());
        Assertions.assertEquals(second, filtered.items().get(0).stockLocationId());
    }

    @Test
    void lowStockListAndValuationReadDerivedBalances() throws Exception {
        long part = env.handles().partStockId();
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "UPDATE parts SET minimum_quantity = 6"
                    + " WHERE part_id = ?", part);
            // fixture receipt carrying a cost, for valuation
            EngineDb.exec(c,
                    "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " unit_cost, reference) VALUES (?, ?, 4, 'receipt',"
                    + " 2.50, 'FIXTURE')", part, env.handles().locationId());
        }
        MockMvc mvc = api();
        mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partId", part, "delta", "1"))))
                .andExpect(status().isOk());
        String lowJson = mvc.perform(get("/api/v1/inventory/low"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        int mine = 0;
        double lowOnHand = -1;
        for (tools.jackson.databind.JsonNode row : json.readTree(lowJson)) {
            if (row.get("partId").asLong() == part) {
                mine++;
                lowOnHand = row.get("onHand").asDouble();
            }
        }
        Assertions.assertEquals(1, mine,
                "exactly one low-stock row for the test part");
        Assertions.assertEquals(5.0, lowOnHand, 0.001);
        // valuation: on hand 5 x latest cost 2.50 = 12.50
        mvc.perform(get("/api/v1/inventory/value"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(12.50));
        Assertions.assertEquals(inventory.valuation().total(),
                inventory.valuationTotal());
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}
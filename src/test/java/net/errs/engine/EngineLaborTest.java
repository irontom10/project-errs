package net.errs.engine;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers
        .jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers
        .status;

import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.GlobalExceptionHandler;
import net.errs.common.web.ShopContext;
import net.errs.internal.labor.LaborService;
import net.errs.internal.labor.LaborApiController;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Labor module integration tests: labor code CRUD with duplicate 409,
 * idempotent labor-price upserts, and the read-only employee overview.
 */
class EngineLaborTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final List<Long> employees = new ArrayList<>();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final LaborService labor = new LaborService(ds, shop);
    private final ObjectMapper json = new ObjectMapper();

    private MockMvc api() {
        return MockMvcBuilders
                .standaloneSetup(new LaborApiController(labor))
                .setControllerAdvice(new GlobalExceptionHandler(
                        new NavRegistry(List.of()), shop))
                .build();
    }

    @Test
    void codeCrudHappyPath() throws Exception {
        MockMvc mvc = api();
        String code = "LC-" + random8();
        String resp = mvc.perform(post("/api/v1/labor/codes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "code", code, "title", "engine diag",
                                "defaultHours", new BigDecimal("1.500"),
                                "taxable", true, "active", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(resp).get("id").asLong();
        mvc.perform(get("/api/v1/labor/codes").param("q", code))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].title").value("engine diag"));
        mvc.perform(put("/api/v1/labor/codes/{id}", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "code", code, "title", "engine diag v2",
                                "active", true))))
                .andExpect(status().isOk());
        Assertions.assertEquals("engine diag v2", labor.code(id).title());
    }

    @Test
    void duplicateCodeIs409AndInvalidIs400() throws Exception {
        MockMvc mvc = api();
        String code = "LCD-" + random8();
        String body = json.writeValueAsString(Map.of(
                "code", code, "title", "dup probe"));
        mvc.perform(post("/api/v1/labor/codes")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/labor/codes")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("Duplicate"));
        mvc.perform(post("/api/v1/labor/codes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "code", "LCD-X", "title", " "))))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/labor/codes/99999999")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "code", "LCD-Y", "title", "missing"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void laborPriceUpsertIsIdempotent() throws Exception {
        long levelId;
        try (Connection c = ds.getConnection()) {
            levelId = TestEnv.insertReturnKey(c,
                    "INSERT INTO price_levels (shop_id, code, description)"
                    + " VALUES (?, 'A', 'retail A')",
                    env.handles().shopId());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        long codeId = labor.createCode(new LaborService.CodeRequest(
                "LCP-" + random8(), "rate probe", null, null, false, true,
                null));
        MockMvc mvc = api();
        String body = json.writeValueAsString(Map.of(
                "laborCodeId", codeId, "levelCode", "A",
                "hourlyRate", new BigDecimal("85.00")));
        mvc.perform(post("/api/v1/labor/prices")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/labor/prices")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        List<LaborService.PriceRow> rows = labor.prices("", 1, 50);
        long matches = rows.stream()
                .filter(r -> r.laborCodeId() == codeId).count();
        Assertions.assertEquals(1, matches,
                "repeated upsert must not duplicate the rate row");
        Assertions.assertEquals(0,
                new BigDecimal("85.00").compareTo(rows.stream()
                        .filter(r -> r.laborCodeId() == codeId)
                        .findFirst().orElseThrow().hourlyRate()));
        Assertions.assertTrue(levelId > 0);
    }

    @Test
    void laborPriceMissingRefsRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep confirmation: putPrice validates the
        // labor code (requireCode) and resolves the price level code
        // at the edge — nonexistent refs are Validation 400, never a
        // raw FK 500 (fk_labor_price_code / fk_labor_price_level).
        MockMvc mvc = api();
        long codeId = labor.createCode(new LaborService.CodeRequest(
                "LCP-FK-" + random8(), "fk sweep", null, null, false,
                true, null));
        // nonexistent labor code
        mvc.perform(post("/api/v1/labor/prices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "laborCodeId", "999999999",
                                "levelCode", "A",
                                "hourlyRate", "85.00"))))
                .andExpect(status().isBadRequest());
        // existing code, nonexistent price level
        mvc.perform(post("/api/v1/labor/prices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "laborCodeId", String.valueOf(codeId),
                                "levelCode", "FK-NOPE",
                                "hourlyRate", "85.00"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void employeeOverviewIsReadOnly() throws Exception {
        long employeeId;
        try (Connection c = ds.getConnection()) {
            employeeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO employees (first_name, last_name)"
                    + " VALUES ('Test', 'Tech')");
            employees.add(employeeId);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        MockMvc mvc = api();
        mvc.perform(get("/api/v1/labor/employees"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.employeeId == " + employeeId
                        + ")]").exists());
        Assertions.assertEquals(0, labor.employees().stream()
                .filter(e -> e.employeeId() == employeeId)
                .findFirst().orElseThrow().laborLines());
    }

    private static String random8() {
        return java.util.UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void closeFixtures() throws Exception {
        // fx-fix-fixture-hygiene: env closure + the overview employee
        // (its WO references die with the env shop, then the row).
        TestEnv.closeAll(env);
        try (Connection c = ds.getConnection()) {
            for (long e : employees) {
                EngineDb.exec(c, "DELETE FROM employees WHERE"
                        + " employee_id = ?", e);
            }
            employees.clear();
        }
    }
}
package net.errs.engine;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .delete;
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
import net.errs.internal.parts.PartService;
import net.errs.internal.parts.PartsApiController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Parts module integration tests against the disposable MariaDB:
 * happy path, invalid input 400, duplicate part number 409, child
 * collection idempotency, and a read-only historical-row read.
 */
class EnginePartsTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final List<Long> plantedParts = new ArrayList<>();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final PartService parts = new PartService(ds, shop);
    private final ObjectMapper json = new ObjectMapper();

    private MockMvc api() {
        return MockMvcBuilders
                .standaloneSetup(new PartsApiController(parts))
                .setControllerAdvice(new GlobalExceptionHandler(
                        new NavRegistry(List.of()), shop))
                .build();
    }

    private long seedPriceLevel(String code) {
        try (Connection c = ds.getConnection()) {
            return TestEnv.insertReturnKey(c,
                    "INSERT INTO price_levels (shop_id, code, description)"
                    + " VALUES (?, ?, ?)", env.handles().shopId(), code,
                    "test " + code);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void createReadUpdateAndPriceSetHappyPath() throws Exception {
        seedPriceLevel("A");
        String number = "PPART-" + java.util.UUID.randomUUID()
                .toString().substring(0, 8);
        MockMvc mvc = api();
        String body = json.writeValueAsString(Map.of(
                "partNumber", number, "description", "brake hose kit",
                "stockItem", true, "minimumQuantity", new BigDecimal("2"),
                "prices", Map.of("A", "10.50")));
        String resp = mvc.perform(post("/api/v1/parts")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(resp).get("id").asLong();

        mvc.perform(get("/api/v1/parts").param("q", number))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].partNumber").value(number))
                .andExpect(jsonPath("$.items[0].prices.A")
                        .value(10.50));

        mvc.perform(get("/api/v1/parts/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.partNumber").value(number))
                .andExpect(jsonPath("$.prices[0].unitPrice").value(10.50));

        mvc.perform(put("/api/v1/parts/{id}", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partNumber", number,
                                "description", "brake hose kit v2",
                                "stockItem", true))))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/parts/{id}/prices", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "levelCode", "A", "unitPrice", "12.00"))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/parts/{id}", id))
                .andExpect(jsonPath("$.description")
                        .value("brake hose kit v2"))
                .andExpect(jsonPath("$.prices[0].unitPrice").value(12.00));
    }

    @Test
    void invalidInputIs400() throws Exception {
        MockMvc mvc = api();
        mvc.perform(post("/api/v1/parts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partNumber", "XBAD",
                                "description", " "))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/parts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partNumber", "XBAD2",
                                "description", "neg min",
                                "minimumQuantity", new BigDecimal("-1")))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/parts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "partNumber", "XBAD3",
                                "description", "bad level",
                                "prices", Map.of("ZZZ", "5.00")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicatePartNumberIs409() throws Exception {
        String number = "PDUP-" + java.util.UUID.randomUUID()
                .toString().substring(0, 8);
        MockMvc mvc = api();
        String body = json.writeValueAsString(Map.of(
                "partNumber", number, "description", "dup probe"));
        mvc.perform(post("/api/v1/parts")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/parts")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("Duplicate"));
    }

    @Test
    void aliasesVendorPartsAndKitsAreIdempotentAndRemovable()
            throws Exception {
        MockMvc mvc = api();
        long kitId = parts.create(new PartService.PartRequest(
                "PKIT-" + random8(), "kit part", null, true, null, null,
                null));
        long compId = parts.create(new PartService.PartRequest(
                "PCOMP-" + random8(), "component part", null, true,
                null, null, null));
        plantedParts.add(kitId);
        plantedParts.add(compId);
        long aliasId = parts.addAlias(kitId, "ALT-1", "alternate");
        org.junit.jupiter.api.Assertions.assertEquals(aliasId,
                parts.addAlias(kitId, "ALT-1", "alternate"),
                "repeated alias submission must be idempotent");
        parts.removeAlias(kitId, aliasId);

        long vpId = parts.addVendorPart(kitId, env.handles().vendorId(),
                "VP-1", new BigDecimal("3.25"));
        org.junit.jupiter.api.Assertions.assertEquals(vpId,
                parts.addVendorPart(kitId, env.handles().vendorId(),
                        "VP-1", new BigDecimal("3.25")));
        parts.removeVendorPart(kitId, vpId);

        parts.addKitComponent(kitId, compId, new BigDecimal("2"));
        parts.addKitComponent(kitId, compId, new BigDecimal("2"));
        org.junit.jupiter.api.Assertions.assertEquals(1,
                parts.get(kitId).kitComponents().size());
        parts.removeKitComponent(kitId, compId);
        org.junit.jupiter.api.Assertions.assertTrue(
                parts.get(kitId).kitComponents().isEmpty());
    }

    @Test
    void historicalImportedRowIsReadOnlyReadable() throws Exception {
        // Read-only view against the first shop in the shared disposable
        // population: imported rows must be readable without mutation.
        long historicalPartId;
        String historicalNumber;
        try (Connection c = ds.getConnection();
             var rs = c.createStatement().executeQuery(
                     "SELECT part_id, part_number FROM parts"
                     + " ORDER BY part_id LIMIT 1")) {
            org.junit.jupiter.api.Assertions.assertTrue(rs.next(),
                    "disposable DB must contain pre-existing parts");
            historicalPartId = rs.getLong(1);
            historicalNumber = rs.getString(2);
        }
        ShopContext firstShop = new ShopContext(ds, 1L);
        PartService readOnly = new PartService(ds, firstShop);
        PartService.PartDetail detail = readOnly.get(historicalPartId);
        org.junit.jupiter.api.Assertions.assertEquals(historicalNumber,
                detail.partNumber());
        org.junit.jupiter.api.Assertions.assertNotNull(
                detail.movements(), "movement history must read");
        PartService.Page<PartService.PartRow> page =
                readOnly.list(historicalNumber, 1, 10);
        org.junit.jupiter.api.Assertions.assertTrue(page.total() >= 1);
        org.junit.jupiter.api.Assertions.assertEquals(historicalNumber,
                page.items().get(0).partNumber());
    }

    @Test
    void catalogSearchPagesPreserveTaxableFlag() throws Exception {
        String prefix = "PAGE-" + random8();
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "INSERT INTO parts (part_number, description, stock_item, taxable)"
                    + " VALUES (?, 'page test', TRUE, TRUE),"
                    + " (?, 'page test', TRUE, FALSE)", prefix + "-1", prefix + "-2");
        }
        var filter = Map.of("partNumber", prefix);
        var first = parts.searchPage(filter, true, 1, 1);
        var last = parts.searchPage(filter, true, 99, 1);
        org.junit.jupiter.api.Assertions.assertEquals(2, first.total());
        org.junit.jupiter.api.Assertions.assertEquals(1, first.items().size());
        org.junit.jupiter.api.Assertions.assertTrue(first.items().get(0).taxable());
        org.junit.jupiter.api.Assertions.assertEquals(2, last.page());
        org.junit.jupiter.api.Assertions.assertFalse(last.items().get(0).taxable());
    }

    @Test
    void catalogColumnFiltersAndSortApplyBeforePagination() throws Exception {
        seedPriceLevel("A");
        String prefix = "GRID-" + random8();
        long a = parts.create(new PartService.PartRequest(prefix + "-1","Zulu",null,true,null,null,Map.of("A",new BigDecimal("30"))));
        long b = parts.create(new PartService.PartRequest(prefix + "-2","Alpha",null,true,null,null,Map.of("A",new BigDecimal("20"))));
        long c = parts.create(new PartService.PartRequest(prefix + "-3","Beta",null,true,null,null,Map.of("A",new BigDecimal("10"))));
        plantedParts.add(a);
        plantedParts.add(b);
        plantedParts.add(c);
        var form = Map.of("f_partNumber",prefix,"f_retailAMin","15","sort","retailA:asc");
        var first = parts.searchPage(form,false,1,1);
        var second = parts.searchPage(form,false,2,1);
        org.junit.jupiter.api.Assertions.assertEquals(2,first.total());
        org.junit.jupiter.api.Assertions.assertEquals(b,first.items().get(0).partId());
        org.junit.jupiter.api.Assertions.assertEquals(a,second.items().get(0).partId());
        var filtered = parts.searchPage(Map.of("f_partNumber",prefix,"f_description","Beta"),false,1,10);
        org.junit.jupiter.api.Assertions.assertEquals(c,filtered.items().get(0).partId());
        org.junit.jupiter.api.Assertions.assertThrows(ErrsException.Validation.class,
                () -> parts.searchPage(Map.of("sort","p.part_id;DROP TABLE parts:asc"),false,1,10));
    }

    private static String random8() {
        return java.util.UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void closeFixtures() {
        // fx-fix-fixture-hygiene: env closure + this class's catalog
        // parts (kit/component/grid) and the raw PAGE- rows.
        TestEnv.closeAll(env);
        if (!plantedParts.isEmpty()) {
            TestEnv.deletePartFixtures(ds, plantedParts.stream()
                    .mapToLong(Long::longValue).toArray());
            plantedParts.clear();
        }
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM parts WHERE part_number"
                    + " LIKE 'PAGE-%'");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
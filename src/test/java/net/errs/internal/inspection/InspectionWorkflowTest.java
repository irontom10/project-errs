package net.errs.internal.inspection;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Round-8 parity: the frmWOSafeSub recording workflow — inspection +
 * inspection_results against a work order and/or an asset, using a
 * template. Legacy surface: tire tread/PSI grid per position plus the
 * fluid/battery/brake checks (corpus 34710-34760). Fixtures are
 * planted per-test with R8WOS markers, self-cleaned, and never assert
 * against ambient rows.
 */
@SpringBootTest
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class InspectionWorkflowTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    javax.sql.DataSource ds;
    @Autowired
    InspectionService inspections;
    @Autowired
    ShopContext shop;

    private final List<Long> inspectionsToDelete = new ArrayList<>();
    private final List<Long> templateIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
    private final List<Long> customerIds = new ArrayList<>();
    private final List<Long> shopIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : inspectionsToDelete) {
            exec("DELETE FROM inspection_results"
                    + " WHERE inspection_id = ?", id);
        }
        for (long id : inspectionsToDelete) {
            exec("DELETE FROM inspections WHERE inspection_id = ?", id);
        }
        for (long id : templateIds) {
            exec("DELETE FROM inspection_template_items"
                    + " WHERE inspection_template_id = ?", id);
            exec("DELETE FROM inspection_templates"
                    + " WHERE inspection_template_id = ?", id);
        }
        for (long id : woIds) {
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (long id : assetIds) {
            exec("DELETE FROM assets WHERE asset_id = ?", id);
        }
        for (long id : customerIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", id);
        }
        for (long id : shopIds) {
            exec("DELETE FROM shops WHERE shop_id = ?", id);
        }
        inspectionsToDelete.clear();
        templateIds.clear();
        woIds.clear();
        assetIds.clear();
        customerIds.clear();
        shopIds.clear();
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

    private long insert(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** customer + asset + work order fixture trio. */
    private long[] woFixture(String number) throws Exception {
        long cid = insert("INSERT INTO customers (customer_kind,"
                + " first_name, last_name) VALUES ('person', 'R8WOS',"
                + " 'Person')");
        customerIds.add(cid);
        long aid = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", number + "-UNIT");
        assetIds.add(aid);
        long wid = insert("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, asset_id, status,"
                + " received_at) VALUES (?, ?, ?, ?, 'open', NOW(6))",
                shop.shopId(), number, cid, aid);
        woIds.add(wid);
        return new long[] {cid, aid, wid};
    }

    private long safetyTemplate() {
        return inspections.ensureDefaultTemplate();
    }

    @Test
    void woFormRendersTheLegacySurface() throws Exception {
        long[] f = woFixture("R8WOSFORM"
                + (System.nanoTime() % 10000000));
        String html = mvc.perform(
                        get("/workorders/" + f[2] + "/safety-inspection"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/inspection/form"))
                .andExpect(content().string(
                        containsString("Safety Inspection")))
                .andExpect(content().string(
                        containsString("Right Front Tire Tread")))
                .andExpect(content().string(containsString("Brakes-F")))
                .andExpect(content().string(containsString("Carwash")))
                .andExpect(content().string(
                        containsString("Save Inspection")))
                .andExpect(content().string(
                        containsString("No inspections recorded yet.")))
                .andExpect(content().string(
                        containsString("name=\"item.RFTread\"")))
                .andExpect(content().string(
                        containsString("name=\"item.RFPSI\"")))
                .andExpect(content().string(
                        containsString("name=\"item.Carwash\"")))
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("SAFETY"),
                "the seeded SAFETY template must be selectable");
        // Reachable from the WO detail Work Order menu and the vehicle
        // detail toolbar (additive links, read-only surfaces).
        mvc.perform(get("/workorders/" + f[2]))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "/workorders/" + f[2] + "/safety-inspection")));
        mvc.perform(get("/vehicles/" + f[1]))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "/vehicles/" + f[1] + "/safety-inspection")));
    }

    @Test
    void recordAgainstWorkOrderPersistsValuesAndKeepsBlanksBlank()
            throws Exception {
        long[] f = woFixture("R8WSREC" + (System.nanoTime() % 10000000));
        long template = safetyTemplate();
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.RFTread", "12/32")
                        .param("item.RFPSI", "80")
                        .param("item.Battery", "ok")
                        .param("item.Wipers", "n/a")
                        .param("item.Coolant", "   ")
                        .param("notes", "R8WOS recorded"))
                .andExpect(status().is3xxRedirection());
        long inspectionId = latestInspectionForWo(f[2]);
        inspectionsToDelete.add(inspectionId);
        InspectionService.InspectionDetail detail =
                inspections.inspection(inspectionId, f[2]);
        assertEquals(f[2], detail.header().workOrderId());
        assertEquals(f[1], detail.header().assetId());
        assertEquals("R8WOS recorded", detail.header().notes());
        Map<String, InspectionService.ResultRow> byCode = new LinkedHashMap<>();
        for (InspectionService.ResultRow r : detail.results()) {
            byCode.put(r.itemCode(), r);
        }
        assertEquals(4, detail.results().size(),
                "only the four submitted values become result rows;"
                + " blank cells stay blank like the legacy datasheet");
        assertEquals("12/32", byCode.get("RFTread").textValue());
        assertEquals(0, byCode.get("RFPSI").numberValue().compareTo(
                new java.math.BigDecimal("80")));
        assertEquals("ok", byCode.get("Battery").textValue());
        assertEquals("n/a", byCode.get("Wipers").textValue());
        assertTrue(!byCode.containsKey("Coolant"),
                "blank cell must not produce a result row");
        // The saved inspection renders back with its values, and the
        // history shows the recorded instance.
        String savedHtml = mvc.perform(get("/workorders/" + f[2]
                        + "/safety-inspection")
                        .param("saved", String.valueOf(inspectionId)))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Recorded inspection")))
                .andExpect(content().string(containsString("12/32")))
                .andReturn().getResponse().getContentAsString();
        assertTrue(savedHtml.contains("R8WOS recorded"));
        // A second inspection with no values records an empty result
        // set (the empty-values state).
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template)))
                .andExpect(status().is3xxRedirection());
        long emptyId = latestInspectionForWo(f[2]);
        inspectionsToDelete.add(emptyId);
        assertEquals(0, inspections.inspection(emptyId, f[2]).results()
                .size());
        mvc.perform(get("/workorders/" + f[2] + "/safety-inspection")
                        .param("saved", String.valueOf(emptyId)))
                .andExpect(content().string(
                        containsString("No values recorded.")));
    }

    @Test
    void recordAgainstVehicleWithoutWorkOrder() throws Exception {
        long[] f = woFixture("R8WSVEH" + (System.nanoTime() % 10000000));
        long template = safetyTemplate();
        mvc.perform(post("/vehicles/" + f[1] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.BrkF", "ok")
                        .param("item.BeltsHoses", "12/32"))
                .andExpect(status().is3xxRedirection());
        long inspectionId = latestInspectionForAsset(f[1]);
        inspectionsToDelete.add(inspectionId);
        InspectionService.InspectionDetail detail =
                inspections.inspection(inspectionId, null);
        assertEquals(null, detail.header().workOrderId());
        assertEquals(f[1], detail.header().assetId());
        assertEquals(2, detail.results().size());
        // Vehicle form history shows the recorded instance.
        mvc.perform(get("/vehicles/" + f[1] + "/safety-inspection"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("SAFETY")))
                .andExpect(content().string(
                        not(containsString("No inspections recorded yet."))));
    }

    @Test
    void missingOrUnknownTemplateKeepsThe4xxContract() throws Exception {
        long[] f = woFixture("R8WSTPL" + (System.nanoTime() % 10000000));
        // missing template id: 400 Validation, never a raw NOT NULL 500
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("item.RFTread", "12/32"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        // blank template id
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // non-numeric template id
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // unknown template id
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", "999999999"))
                .andExpect(status().isNotFound())
                .andExpect(model().attribute("kind", "NotFound"));
        assertEquals(0, countInspectionsForWo(f[2]),
                "rejected submissions must not record anything");
        // Service level: a null template id is a caller error too.
        assertThrows(ErrsException.Validation.class,
                () -> inspections.recordInspection(f[2], f[1], null,
                        null, Map.of()));
    }

    @Test
    void badNumberValueKeepsThe400Contract() throws Exception {
        long[] f = woFixture("R8WSNUM" + (System.nanoTime() % 10000000));
        long template = safetyTemplate();
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.RFPSI", "eighty"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        assertEquals(0, countInspectionsForWo(f[2]),
                "a rejected value must not leave a partial inspection");
    }

    @Test
    void numberValueOverflowKeepsThe400Contract() throws Exception {
        long[] f = woFixture("R8WSOVR" + (System.nanoTime() % 10000000));
        long template = safetyTemplate();
        // 16 integer digits overflow number_value DECIMAL(20,5) — MySQL
        // 1264 / H2 22001 both surface as Invariant 500 today; a
        // Validation 400 is owed (F4-family width cap, profile-neutral).
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.RFPSI", "9999999999999999"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        // Exponent garbage overflows the column too.
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.RFPSI", "1E+30"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // Negative overflow is the same class.
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.RFPSI", "-9999999999999999"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        assertEquals(0, countInspectionsForWo(f[2]),
                "rejected values must not leave a partial inspection");
        // Exactly-at-width (15 integer digits) stays accepted — the
        // QA-3 contract.
        mvc.perform(post("/workorders/" + f[2] + "/safety-inspection")
                        .param("templateId", String.valueOf(template))
                        .param("item.RFPSI", "999999999999999"))
                .andExpect(status().is3xxRedirection());
        long id = latestInspectionForWo(f[2]);
        inspectionsToDelete.add(id);
        InspectionService.InspectionDetail detail =
                inspections.inspection(id, f[2]);
        assertEquals(0, detail.results().stream()
                .filter(r -> "RFPSI".equals(r.itemCode()))
                .map(r -> r.numberValue())
                .findFirst().orElseThrow()
                .compareTo(new java.math.BigDecimal("999999999999999")));
    }

    @Test
    void foreignShopWorkOrderIsInvisible() throws Exception {
        long foreignShop = insert("INSERT INTO shops (name)"
                + " VALUES ('TEST SHOP R8WOS isolation')");
        shopIds.add(foreignShop);
        long cid = insert("INSERT INTO customers (customer_kind,"
                + " first_name, last_name) VALUES ('person', 'R8WOSX',"
                + " 'Person')");
        customerIds.add(cid);
        long aid = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', 'R8WOSX-UNIT')");
        assetIds.add(aid);
        long wid = insert("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, asset_id, status,"
                + " received_at) VALUES (?, 'R8WOSX', ?, ?, 'open',"
                + " NOW(6))", foreignShop, cid, aid);
        woIds.add(wid);
        mvc.perform(get("/workorders/" + wid + "/safety-inspection"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
        assertThrows(ErrsException.NotFound.class,
                () -> inspections.recordInspection(wid, aid,
                        safetyTemplate(), null, Map.of()));
    }

    @Test
    void workOrderWithoutAssetIsRejected() throws Exception {
        long cid = insert("INSERT INTO customers (customer_kind,"
                + " first_name, last_name) VALUES ('person', 'R8WOSN',"
                + " 'Person')");
        customerIds.add(cid);
        long wid = insert("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, status, received_at)"
                + " VALUES (?, ?, ?, 'open', NOW(6))",
                shop.shopId(), "R8WOSNA" + (System.nanoTime() % 10000000),
                cid);
        woIds.add(wid);
        mvc.perform(post("/workorders/" + wid + "/safety-inspection")
                        .param("templateId",
                                String.valueOf(safetyTemplate())))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        assertThrows(ErrsException.Validation.class,
                () -> inspections.recordInspection(wid, 0,
                        safetyTemplate(), null, Map.of()));
    }

    @Test
    void templateWithRecordedInspectionsCannotBeDeleted() throws Exception {
        long[] f = woFixture("R8WSDEL" + (System.nanoTime() % 10000000));
        long template = safetyTemplate();
        long inspectionId = inspections.recordInspection(f[2], f[1],
                template, null, Map.of("Battery", "ok"));
        inspectionsToDelete.add(inspectionId);
        mvc.perform(post("/workorders/safety-inspection-templates/"
                        + template + "/delete"))
                .andExpect(status().isConflict())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "State"));
        // The seed survives; an item carrying results cannot be
        // removed from an editable template either.
        long custom = trackTemplate("R8WOSITM"
                + (System.nanoTime() % 10000000),
                List.of(new InspectionService.ItemForm("A1", "Alpha",
                        "text", null),
                        new InspectionService.ItemForm("N1", "Number",
                        "number", null)));
        long customInspection = inspections.recordInspection(null, f[1],
                custom, null, Map.of("A1", "kept"));
        inspectionsToDelete.add(customInspection);
        mvc.perform(post("/workorders/safety-inspection-templates/"
                        + custom)
                        .param("code", "R8WOSITM-EDIT")
                        .param("name", "item removal guard")
                        .param("active", "on")
                        .param("itemCode", "N1")
                        .param("itemLabel", "Number")
                        .param("itemKind", "number"))
                .andExpect(status().isConflict())
                .andExpect(model().attribute("kind", "State"));
        // Removing the unreferenced item succeeds.
        mvc.perform(post("/workorders/safety-inspection-templates/"
                        + custom)
                        .param("code", "R8WOSITM-EDIT")
                        .param("name", "item removal guard")
                        .param("active", "on")
                        .param("itemCode", "A1", "N1")
                        .param("itemLabel", "Alpha renamed", "Number")
                        .param("itemKind", "text", "number"))
                .andExpect(status().is3xxRedirection());
        assertEquals(2, inspections.template(custom).items().size());
        assertEquals("Alpha renamed",
                inspections.template(custom).items().get(0).label());
    }

    @Test
    void inspectionDetailIsShopScopedForWorkOrderInspections()
            throws Exception {
        long[] f = woFixture("R8WSSCP" + (System.nanoTime() % 10000000));
        long inspectionId = inspections.recordInspection(f[2], f[1],
                safetyTemplate(), null, Map.of("Wipers", "ok"));
        inspectionsToDelete.add(inspectionId);
        // Viewing through a different work order id is a miss.
        assertThrows(ErrsException.NotFound.class,
                () -> inspections.inspection(inspectionId, f[2] + 1));
        // Asset-only inspections follow the shared asset population
        // (documented scoping), so they stay readable without a WO.
        assertNotNull(inspections.inspection(inspectionId, null));
    }

    private long trackTemplate(String code,
                               List<InspectionService.ItemForm> items) {
        long id = 0;
        try {
            id = inspections.createTemplate(code, code, items);
        } catch (ErrsException e) {
            throw e;
        }
        templateIds.add(id);
        return id;
    }

    private long latestInspectionForWo(long woId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MAX(inspection_id) FROM inspections"
                     + " WHERE work_order_id = ?")) {
            ps.setLong(1, woId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long latestInspectionForAsset(long assetId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MAX(inspection_id) FROM inspections"
                     + " WHERE asset_id = ? AND work_order_id IS NULL")) {
            ps.setLong(1, assetId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long countInspectionsForWo(long woId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM inspections"
                     + " WHERE work_order_id = ?")) {
            ps.setLong(1, woId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}

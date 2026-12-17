package net.errs.internal.inspection;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Round-8 parity: frmWOSafeSub template library. The legacy safety
 * inspection datasheet was a hard-coded subform of frmWorkordersEdit
 * (corpus 3061, tblWOSafe columns kb/03-db-schema-raw.sql:1315); the
 * ERRS counterpart is the baseline inspection_templates schema with a
 * SAFETY seed derived 1:1 from the legacy column set. Fixtures are
 * planted per-test and removed in cleanup; the SAFETY seed itself is
 * intended product data and stays.
 */
@SpringBootTest
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class InspectionTemplateLibraryTest {

    /** The tblWOSafe column set (kb/03-db-schema-raw.sql:1315) minus
     *  WorkOrderID (the WO link): the SAFETY seed must mirror it
     *  exactly, item_code for item_code. */
    private static final List<String> TBLWOSAFE_ITEM_CODES = List.of(
            "RFTread", "LFTread", "RRTread", "LRTread", "SpareTread",
            "RFPSI", "LFPSI", "RRPSI", "LRPSI", "SparePSI",
            "BrkF", "BrkR", "Battery", "Coolant", "ChassisLube",
            "AirFilter", "TransFluid", "DiffAxelFluid", "PSFluid",
            "WasherFluid", "BrkFluid", "BatteryWater", "Wipers",
            "BeltsHoses", "Carwash");

    @Autowired
    MockMvc mvc;
    @Autowired
    javax.sql.DataSource ds;
    @Autowired
    InspectionService inspections;

    private final List<Long> templateIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : templateIds) {
            exec("DELETE FROM inspection_template_items"
                    + " WHERE inspection_template_id = ?", id);
            exec("DELETE FROM inspection_templates"
                    + " WHERE inspection_template_id = ?", id);
        }
        templateIds.clear();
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

    private long track(long id) {
        templateIds.add(id);
        return id;
    }

    @Test
    void safetySeedMirrorsTheLegacyWOSafeColumns() throws Exception {
        mvc.perform(get("/workorders/safety-inspection-templates"))
                .andExpect(status().isOk())
                .andExpect(view().name(
                        "internal/pages/inspection/templates"))
                .andExpect(content().string(
                        containsString("Inspection Templates")))
                .andExpect(content().string(
                        containsString("Vehicle Safety Inspection")));
        // The seed is idempotent: same id on repeated opens.
        long first = inspections.ensureDefaultTemplate();
        assertEquals(first, inspections.ensureDefaultTemplate(),
                "SAFETY seed must be idempotent");
        InspectionService.TemplateDetail safety =
                inspections.template(first);
        assertEquals(InspectionService.DEFAULT_TEMPLATE_CODE,
                safety.template().code());
        assertTrue(safety.template().active());
        List<String> codes = safety.items().stream()
                .map(InspectionService.ItemRow::code).toList();
        assertEquals(TBLWOSAFE_ITEM_CODES, codes,
                "SAFETY items must mirror the tblWOSafe columns 1:1");
        // Tread columns are text, PSI columns are numbers with unit PSI
        // (legacy Text(50) / Long Integer, kb/03:1315).
        for (InspectionService.ItemRow item : safety.items()) {
            if (item.code().endsWith("PSI")) {
                assertEquals("number", item.kind());
                assertEquals("PSI", item.unit());
            } else {
                assertEquals("text", item.kind());
            }
        }
    }

    @Test
    void librarySearchKeepsTheEmptyMatchState() throws Exception {
        mvc.perform(get("/workorders/safety-inspection-templates")
                        .param("q", "R8WOSZZZNOMATCH"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("No inspection templates match.")))
                .andExpect(content().string(not(containsString(
                        "insp-tpl-code-"))));
    }

    @Test
    void createUpdateDeleteRoundTrip() throws Exception {
        long id = track(inspections.createTemplate("R8WOST1",
                "R8WOS round trip", List.of(
                        new InspectionService.ItemForm("A1", "Alpha",
                                "text", null),
                        new InspectionService.ItemForm("N1", "Number",
                                "number", "PSI"))));
        mvc.perform(get("/workorders/safety-inspection-templates")
                        .param("q", "R8WOST1"))
                .andExpect(content().string(containsString("R8WOST1")))
                .andExpect(content().string(containsString("R8WOS round trip")));
        // Edit page renders the stored items.
        mvc.perform(get("/workorders/safety-inspection-templates/" + id))
                .andExpect(status().isOk())
                .andExpect(view().name(
                        "internal/pages/inspection/template-edit"))
                .andExpect(content().string(containsString("Alpha")))
                .andExpect(content().string(containsString("Number")));
        // Update: rename + add a boolean item.
        mvc.perform(post("/workorders/safety-inspection-templates/" + id)
                        .param("code", "R8WOST1")
                        .param("name", "R8WOS renamed")
                        .param("active", "on")
                        .param("itemCode", "A1", "N1", "B1")
                        .param("itemLabel", "Alpha", "Number", "Checked")
                        .param("itemKind", "text", "number", "boolean")
                        .param("itemUnit", "", "PSI", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/workorders/safety-inspection-templates"));
        mvc.perform(get("/workorders/safety-inspection-templates")
                        .param("q", "R8WOS renamed"))
                .andExpect(content().string(containsString("R8WOST1")));
        InspectionService.TemplateDetail updated =
                inspections.template(id);
        assertEquals(3, updated.items().size());
        assertEquals("boolean", updated.items().get(2).kind());
        // Delete.
        mvc.perform(post("/workorders/safety-inspection-templates/"
                        + id + "/delete"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/workorders/safety-inspection-templates")
                        .param("q", "R8WOST1"))
                .andExpect(content().string(
                        containsString("No inspection templates match.")));
    }

    @Test
    void createViaFormRedirectsToTheEditor() throws Exception {
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST2")
                        .param("name", "R8WOS form created")
                        .param("itemCode", "X1")
                        .param("itemLabel", "Ex ray")
                        .param("itemKind", "text")
                        .param("itemUnit", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern(
                        "/workorders/safety-inspection-templates/*"));
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT inspection_template_id FROM"
                     + " inspection_templates WHERE code = 'R8WOST2'");
             var rs = ps.executeQuery()) {
            assertTrue(rs.next(), "form-created template missing");
            track(rs.getLong(1));
        }
    }

    @Test
    void validationKeepsThe400Contract() throws Exception {
        // missing code
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "")
                        .param("name", "n")
                        .param("itemCode", "A")
                        .param("itemLabel", "a")
                        .param("itemKind", "text"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        // missing name
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST3")
                        .param("name", "  ")
                        .param("itemCode", "A")
                        .param("itemLabel", "a")
                        .param("itemKind", "text"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // unknown kind
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST3")
                        .param("name", "n")
                        .param("itemCode", "A")
                        .param("itemLabel", "a")
                        .param("itemKind", "video"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // duplicate item code
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST3")
                        .param("name", "n")
                        .param("itemCode", "A", "A")
                        .param("itemLabel", "a", "b")
                        .param("itemKind", "text", "text"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // no items at all
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST3")
                        .param("name", "n")
                        .param("itemCode", "")
                        .param("itemLabel", "")
                        .param("itemKind", "text"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
        // overlong name
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST3")
                        .param("name", "n".repeat(201))
                        .param("itemCode", "A")
                        .param("itemLabel", "a")
                        .param("itemKind", "text"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void duplicateCodeKeepsThe409Contract() throws Exception {
        long id = track(inspections.createTemplate("R8WOST4", "first",
                List.of(new InspectionService.ItemForm("A", "a",
                        "text", null))));
        mvc.perform(post("/workorders/safety-inspection-templates")
                        .param("code", "R8WOST4")
                        .param("name", "second")
                        .param("itemCode", "B")
                        .param("itemLabel", "b")
                        .param("itemKind", "text"))
                .andExpect(status().isConflict())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Duplicate"));
        mvc.perform(post("/workorders/safety-inspection-templates/" + id)
                        .param("code",
                                InspectionService.DEFAULT_TEMPLATE_CODE)
                        .param("name", "clash")
                        .param("active", "on")
                        .param("itemCode", "A")
                        .param("itemLabel", "a")
                        .param("itemKind", "text"))
                .andExpect(status().isConflict());
    }

    @Test
    void unknownIdsKeepThe404Contract() throws Exception {
        mvc.perform(get("/workorders/safety-inspection-templates/999999999"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
        mvc.perform(post("/workorders/safety-inspection-templates/999999999")
                        .param("code", "t")
                        .param("name", "n")
                        .param("itemCode", "A")
                        .param("itemLabel", "a")
                        .param("itemKind", "text"))
                .andExpect(status().isNotFound())
                .andExpect(model().attribute("kind", "NotFound"));
        mvc.perform(post("/workorders/safety-inspection-templates/999999999"
                        + "/delete"))
                .andExpect(status().isNotFound())
                .andExpect(model().attribute("kind", "NotFound"));
    }
}

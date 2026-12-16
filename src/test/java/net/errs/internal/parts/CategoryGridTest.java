package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Part Categories runs on the shared list grid: 200 + grid model shape
 *  + one filter and one sort assertion (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CategoryGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    PartService parts;
    @Autowired
    javax.sql.DataSource ds;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/parts/categories"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Markup matrix"),
                "the pricing action column must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(3, ((java.util.List<?>) model.get("columns")).size(),
                "three grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void columnFiltersAndSortsApply() {
        String run = String.valueOf(System.nanoTime());
        parts.addCategory("GCA-" + run, "Grid Cat A" + run);
        parts.addCategory("GCB-" + run, "Grid Cat B" + run);

        // The disposable dev DB persists across runs: assert only this
        // run's fixtures (tree convention).
        var filtered = parts.categoryPage(1, 500,
                Map.of("f_name", "Grid Cat A" + run));
        assertEquals(1, filtered.total(),
                "the name filter must match the fixture literally");
        assertEquals("Grid Cat A" + run, filtered.items().get(0).name());

        var asc = parts.categoryPage(1, 500,
                Map.of("f_name", "Grid Cat", "order", "name:asc"));
        assertTrue(asc.items().get(0).name().startsWith("Grid Cat A"),
                "name:asc must sort the fixtures A before B");
        var desc = parts.categoryPage(1, 500,
                Map.of("f_name", "Grid Cat", "order", "name:desc"));
        assertTrue(desc.items().get(0).name().startsWith("Grid Cat B"),
                "name:desc must sort the fixtures B before A");
    }

    @Test
    void overwidthCategoryRejectedAtEntry() throws Exception {
        String run = String.valueOf(System.nanoTime());
        // category_code VARCHAR(100), name VARCHAR(150): overflow is
        // a Validation (QA F4), never a database Invariant.
        assertThrows(ErrsException.Validation.class,
                () -> parts.addCategory("C".repeat(101), "Long Code"));
        assertThrows(ErrsException.Validation.class,
                () -> parts.addCategory("GCW-" + run, "N".repeat(151)));
        // exactly at width is accepted (QA F4 contract)
        String code = "GCX-" + run;
        code = code + "X".repeat(100 - code.length());
        long id = parts.addCategory(code, "N".repeat(150));
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM part_categories WHERE category_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }
}

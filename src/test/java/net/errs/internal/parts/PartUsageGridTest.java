package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Map;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Parts Usage runs on the shared list grid: 200 + grid model shape +
 *  cascade, filter and sort assertions (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PartUsageGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    PartUsageService usage;
    @Autowired
    ShopContext shop;
    @Autowired
    javax.sql.DataSource ds;

    private void line(String run, String partNumber, String model)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO part_usage (shop_id, part_number,"
                     + " early_year, late_year, make, model, comments)"
                     + " VALUES (?, ?, '1990', '2002', ?, ?, 'grid fixture')")) {
            ps.setLong(1, shop.shopId());
            ps.setString(2, partNumber);
            ps.setString(3, "Grid Make " + run);
            ps.setString(4, model);
            ps.executeUpdate();
        }
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/parts/usage"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Select a make to list usage lines."),
                "the legacy cascade hint must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(5, ((java.util.List<?>) model.get("columns")).size(),
                "five grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void cascadeFiltersAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        line(run, "Grid Use A" + run, "Grid Model A");
        line(run, "Grid Use B" + run, "Grid Model B");
        String make = "Grid Make " + run;

        // Legacy cascade: no make chosen, no lines.
        assertEquals(0, usage.gridPage(1, 500, Map.of()).total(),
                "a blank make must list no usage lines");

        var byMake = usage.gridPage(1, 500, Map.of("make", make));
        assertEquals(2, byMake.total(),
                "the chosen make must list exactly this run's fixtures");

        var filtered = usage.gridPage(1, 500,
                Map.of("make", make, "f_partNumber", "Grid Use A" + run));
        assertEquals(1, filtered.total(),
                "the part filter must match the fixture literally");

        var asc = usage.gridPage(1, 500,
                Map.of("make", make, "order", "partNumber:asc"));
        assertEquals("Grid Use A" + run, asc.items().get(0).partNumber(),
                "partNumber:asc must sort the fixtures A before B");
        var desc = usage.gridPage(1, 500,
                Map.of("make", make, "order", "partNumber:desc"));
        assertEquals("Grid Use B" + run, desc.items().get(0).partNumber(),
                "partNumber:desc must sort the fixtures B before A");

        var byModel = usage.gridPage(1, 500,
                Map.of("make", make, "model", "Grid Model B"));
        assertEquals(1, byModel.total(),
                "the model filter must narrow within the make");
    }
}

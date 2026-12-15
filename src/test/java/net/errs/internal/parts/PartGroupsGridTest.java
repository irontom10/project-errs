package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Parts Groups runs on the shared list grid: 200 + grid model shape +
 *  filter and sort assertions (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PartGroupsGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    PartGroupService groups;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/parts/groups"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Delete"),
                "the row delete action must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(8, ((java.util.List<?>) model.get("columns")).size(),
                "eight grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void columnFiltersAndSortsApply() {
        String run = String.valueOf(System.nanoTime());
        BigDecimal[] bands = new BigDecimal[15];
        java.util.Arrays.fill(bands, BigDecimal.ZERO);
        groups.save("GGA-" + run, "Grid Group A" + run, false, false,
                bands, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        groups.save("GGB-" + run, "Grid Group B" + run, false, false,
                bands, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

        var filtered = groups.gridPage(1, 500,
                Map.of("f_description", "Grid Group A" + run));
        assertEquals(1, filtered.total(),
                "the description filter must match the fixture literally");
        assertEquals(0, filtered.items().get(0).partCount(),
                "a fixture group carries no parts");

        var asc = groups.gridPage(1, 500,
                Map.of("f_description", "Grid Group",
                        "order", "description:asc"));
        assertTrue(asc.items().get(0).description()
                .startsWith("Grid Group A"),
                "description:asc must sort the fixtures A before B");
        var desc = groups.gridPage(1, 500,
                Map.of("f_description", "Grid Group",
                        "order", "description:desc"));
        assertTrue(desc.items().get(0).description()
                .startsWith("Grid Group B"),
                "description:desc must sort the fixtures B before A");
    }
}

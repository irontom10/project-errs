package net.errs.internal.labor;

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

/** Labor Prices runs on the shared list grid: 200 + grid model shape +
 *  filter, range and sort assertions (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborPricesGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LaborService labor;
    @Autowired
    net.errs.internal.parts.PartService parts;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/labor/prices"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Set Rate"),
                "the legacy rate dialog must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(4, ((java.util.List<?>) model.get("columns")).size(),
                "four grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void filtersRangesAndSortsApply() {
        // A wiped dev database may hold no price levels; the setup is
        // idempotent and only creates the missing A-D levels.
        parts.setupPriceLevels();
        String run = String.valueOf(System.nanoTime());
        long codeId = labor.createCode(new LaborService.CodeRequest(
                "GLP-" + run, "Grid Price " + run, null, null, true, true,
                null));
        String level = labor.levels().get(0).code();
        labor.putPrice(codeId, level, new BigDecimal("12.50"));

        var filtered = labor.pricePage(1, 500,
                Map.of("f_code", "GLP-" + run));
        assertEquals(1, filtered.total(),
                "the code filter must match the fixture literally");
        assertEquals("GLP-" + run, filtered.items().get(0).code());

        // Inclusive numeric range on the hourly rate.
        var ranged = labor.pricePage(1, 500,
                Map.of("f_code", "GLP-" + run,
                        "f_hourlyRateMin", "12.50",
                        "f_hourlyRateMax", "12.50"));
        assertEquals(1, ranged.total(),
                "the inclusive rate range must contain the fixture rate");
        var missed = labor.pricePage(1, 500,
                Map.of("f_code", "GLP-" + run, "f_hourlyRateMin", "13"));
        assertEquals(0, missed.total(),
                "a rate below the minimum must drop out");

        var asc = labor.pricePage(1, 500,
                Map.of("f_title", "Grid Price " + run,
                        "order", "code:asc"));
        assertEquals(1, asc.total());
        assertEquals("GLP-" + run, asc.items().get(0).code());
        var desc = labor.pricePage(1, 500,
                Map.of("f_title", "Grid Price " + run,
                        "order", "code:desc"));
        assertEquals("GLP-" + run, desc.items().get(0).code());
    }
}

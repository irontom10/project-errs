package net.errs.internal.labor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Labor Track Types runs on the shared list grid: 200 + grid model
 *  shape + one filter and one sort assertion (campaign: unified list
 *  grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborTrackGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LaborService labor;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/labor/tracks"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Add Labor Track Type"),
                "the legacy add dialog must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(2, ((java.util.List<?>) model.get("columns")).size(),
                "two grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void columnFiltersAndSortsApply() {
        String run = String.valueOf(System.nanoTime());
        labor.addTrack("GTA-" + run, "Grid Track A" + run);
        labor.addTrack("GTB-" + run, "Grid Track B" + run);

        var filtered = labor.trackPage(1, 500,
                Map.of("f_description", "Grid Track A" + run));
        assertEquals(1, filtered.total(),
                "the description filter must match the fixture literally");

        var asc = labor.trackPage(1, 500,
                Map.of("f_description", "Grid Track", "order", "description:asc"));
        assertTrue(asc.items().get(0).description().startsWith("Grid Track A"),
                "description:asc must sort the fixtures A before B");
        var desc = labor.trackPage(1, 500,
                Map.of("f_description", "Grid Track", "order", "description:desc"));
        assertTrue(desc.items().get(0).description().startsWith("Grid Track B"),
                "description:desc must sort the fixtures B before A");
    }
}

package net.errs.internal.canned;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** The canned list search form must target the list route: /canned
 *  renders the maintenance splash, which drops the query (regression:
 *  searching from the list navigated to the splash and lost q). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CannedListSearchTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    CannedJobsService canned;

    @Test
    void listSearchTargetsTheListRouteAndFilters() throws Exception {
        String code = "CLS-" + Math.abs(System.nanoTime() % 100000000L);
        long id = canned.saveCannedJob(Map.of(
                "code", code, "name", "Canned List Search"));
        try {
            MvcResult hit = mvc.perform(get("/canned/list").param("q", code))
                    .andExpect(status().isOk()).andReturn();
            String html = hit.getResponse().getContentAsString();
            assertTrue(html.contains("action=\"/canned/list\""),
                    "search form must post to /canned/list");
            assertTrue(html.contains(code), "matching job must render");

            MvcResult miss = mvc.perform(
                    get("/canned/list").param("q", "CLS-NOMATCH-XYZ"))
                    .andExpect(status().isOk()).andReturn();
            assertFalse(miss.getResponse().getContentAsString().contains(code),
                    "non-matching query must filter the job out");
        } finally {
            // keep the legacy active-only view clean: soft-delete
            // this run's fixture
            canned.deactivate(id);
        }
    }
}

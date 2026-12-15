package net.errs.internal.canned;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** Canned datasheet ported to the shared ListGrid: live-filter form,
 *  shared head/controls/pager fragments, q search retained (legacy
 *  regression), the active dropdown as an extra filter and no
 *  primary-key column. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CannedGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    CannedJobsService canned;

    @Test
    void cannedListRendersTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/canned/list"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("action=\"/canned/list\""),
                "form still targets the list route");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Additional filters"),
                "active dropdown lives in the details block");
        assertFalse(html.contains("<th>ID</th>"),
                "the primary key column must not render");
    }

    @Test
    void qSearchAndActiveFilterShareThePredicate() {
        // unique code AND name per run: canned_jobs is a shared
        // global table, and the name filter must match only this
        // run's fixture (fixtures from earlier runs must not
        // inflate the count)
        String code = "CGT-" + Math.abs(System.nanoTime() % 100000000L);
        String name = "Canned Grid Test " + code;
        long id = canned.saveCannedJob(Map.of("code", code, "name", name));
        try {
            var hit = canned.gridPage(code, "active", 1, 50, Map.of());
            assertEquals(1, hit.total(), "q finds the saved job");
            assertTrue(hit.items().stream()
                    .anyMatch(r -> code.equals(r.get("code"))));
            var inactive = canned.gridPage(code, "inactive", 1, 50, Map.of());
            assertEquals(0, inactive.total(),
                    "the active dropdown partitions the list");
            var all = canned.gridPage(null, "", 1, 500,
                    Map.of("f_name", name));
            assertEquals(1, all.total(),
                    "column filters feed the same predicate");
        } finally {
            // keep the legacy active-only view clean: soft-delete
            // this run's fixture
            canned.deactivate(id);
        }
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/canned/list").param("order", "name:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"name:asc\""),
                "the sort button toggles to the opposite direction");
    }
}
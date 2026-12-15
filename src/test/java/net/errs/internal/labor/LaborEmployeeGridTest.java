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

/** Employee Rate Overview runs on the shared list grid: 200 + grid
 *  model shape + filter and sort assertions (campaign: unified list
 *  grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class LaborEmployeeGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LaborService labor;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/labor/employees"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        var model = res.getModelAndView().getModel();
        assertEquals(7, ((java.util.List<?>) model.get("columns")).size(),
                "seven grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void filtersAndSortsApplyOverTheStatsTable() {
        var all = labor.employeePage(1, 500, Map.of());
        assertTrue(all.total() > 0, "the dev shop carries employees");
        assertTrue(all.items().stream().allMatch(r -> r.laborLines() >= 0),
                "labor line counts are never negative");

        String name = all.items().get(0).firstName() + " "
                + all.items().get(0).lastName();
        var filtered = labor.employeePage(1, 500,
                Map.of("f_employee", name.trim()));
        assertTrue(filtered.total() >= 1,
                "an existing employee name must match");
        assertTrue(filtered.items().stream().allMatch(r ->
                (r.firstName() + " " + r.lastName()).trim().contains(
                        name.trim())),
                "the employee filter must match literally");

        var asc = labor.employeePage(1, 500,
                Map.of("order", "employee:asc"));
        var names = asc.items().stream()
                .map(r -> (r.firstName() + " " + r.lastName()).trim())
                .toList();
        for (int i = 1; i < names.size(); i++) {
            assertTrue(names.get(i - 1).compareToIgnoreCase(
                    names.get(i)) <= 0,
                    "employee:asc must sort ascending at index " + i);
        }
    }
}

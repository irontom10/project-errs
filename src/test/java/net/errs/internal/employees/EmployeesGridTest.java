package net.errs.internal.employees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Employees runs on the shared list grid: 200 + grid model shape +
 *  filter, status-scope and sort assertions (campaign: unified list
 *  grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EmployeesGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    EmployeesService employees;

    private void employee(String first, String last, boolean active) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("firstName", first);
        form.put("lastName", last);
        form.put("active", String.valueOf(active));
        employees.saveEmployee(form);
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/employees"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        var model = res.getModelAndView().getModel();
        assertEquals(5, ((java.util.List<?>) model.get("columns")).size(),
                "five grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void columnFiltersStatusScopeAndSortsApply() {
        String run = String.valueOf(System.nanoTime());
        employee("Grid Emp", "A" + run, true);
        employee("Grid Emp", "B" + run, true);
        employee("Grid Emp", "C" + run, false);

        var filtered = employees.gridPage(1, 500,
                Map.of("f_name", "Grid Emp A" + run));
        assertEquals(1, filtered.total(),
                "the name filter must match the fixture literally");

        // Legacy default: active employees only.
        var active = employees.gridPage(1, 500,
                Map.of("f_name", "Grid Emp C" + run));
        assertEquals(0, active.total(),
                "inactive fixtures stay out of the default active scope");
        var inactive = employees.gridPage(1, 500,
                Map.of("f_name", "Grid Emp C" + run, "status", "inactive"));
        assertEquals(1, inactive.total(),
                "the status filter must expose inactive employees");

        var asc = employees.gridPage(1, 500,
                Map.of("f_name", "Grid Emp", "order", "name:asc"));
        assertTrue(asc.items().stream()
                .anyMatch(r -> r.name().equals("Grid Emp A" + run)),
                "name:asc must include the A fixture");
        assertTrue(asc.items().get(0).name().compareTo(
                asc.items().get(asc.items().size() - 1).name()) <= 0,
                "name:asc must sort ascending");
        var desc = employees.gridPage(1, 500,
                Map.of("f_name", "Grid Emp", "status", "all",
                        "order", "name:desc"));
        assertTrue(desc.items().get(0).name().compareTo(
                desc.items().get(desc.items().size() - 1).name()) >= 0,
                "name:desc must sort descending");
    }
}

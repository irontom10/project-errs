package net.errs.internal.employees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        assertEquals(8, ((java.util.List<?>) model.get("columns")).size(),
                "eight grid columns are defined (legacy Employee List"
                + " Supervisor/Address/CSZ join, 0024)");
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

    /** 0024: the frmEmployees parity fields round-trip through the
     *  save form into the detail head row and the legacy Employee
     *  List grid columns (name carries the middle initial, the CSZ
     *  column joins city/state/zip); over-wide and unknown pay type
     *  inputs reject at the edge (CONVENTIONS §6 invalid input). */
    @Test
    void parityFieldsRoundTripThroughFormGridAndDetail() {
        String run = String.valueOf(System.nanoTime());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("firstName", "Parity");
        form.put("lastName", "Emp" + run);
        form.put("middleName", "A");
        form.put("supervisor", "TONY");
        form.put("addressLine1", "212 WEST 1ST. AVE");
        form.put("city", "ALBANY");
        form.put("state", "GA");
        form.put("zip", "31701");
        form.put("homePhone", "2292913542");
        form.put("ssn", "000000000");
        form.put("birthDate", "2003-04-02");
        form.put("comments", "CELL 291-3542");
        form.put("sexMale", "true");
        form.put("pay", "9.00");
        long id = employees.saveEmployee(form);
        var detail = employees.detail(id);
        assertEquals("A", detail.get("middleName"));
        assertEquals("TONY", detail.get("supervisor"));
        assertEquals("212 WEST 1ST. AVE", detail.get("addressLine1"));
        assertEquals("ALBANY", detail.get("city"));
        assertEquals("GA", detail.get("state"));
        assertEquals("31701", detail.get("zip"));
        assertEquals("2292913542", detail.get("homePhone"));
        assertEquals("CELL 291-3542", detail.get("comments"));
        assertEquals(Boolean.TRUE, detail.get("sexMale"));
        assertEquals(0, ((java.math.BigDecimal) detail.get("pay"))
                .compareTo(new java.math.BigDecimal("9.00")));
        var grid = employees.gridPage(1, 500,
                Map.of("f_name", "Parity A Emp" + run));
        assertEquals(1, grid.total(),
                "the grid name column carries the middle initial");
        var row = grid.items().get(0);
        assertEquals("Parity A Emp" + run, row.name());
        assertEquals("TONY", row.supervisor());
        assertEquals("212 WEST 1ST. AVE", row.address());
        assertEquals("ALBANY, GA 31701", row.csz());

        Map<String, String> wide = new LinkedHashMap<>(form);
        wide.put("employeeId", String.valueOf(id));
        wide.put("supervisor", "x".repeat(101));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> employees.saveEmployee(wide),
                "an over-wide supervisor is a 400, never a MySQL 1406");
        Map<String, String> dangling = new LinkedHashMap<>(form);
        dangling.put("employeeId", String.valueOf(id));
        dangling.put("payTypeId", "999999999");
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> employees.saveEmployee(dangling),
                "an unknown pay type is a 400, never a raw FK 500");
    }
}

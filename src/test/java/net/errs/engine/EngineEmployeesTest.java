package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.Map;
import net.errs.internal.employees.EmployeesService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** Employees CRUD, appointments, validation. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineEmployeesTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    EmployeesService employees;

    private MvcResult call(String url, Object body, int expected)
            throws Exception {
        return mvc.perform(post(url)
                .contentType("application/json")
                .content(mapper.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn();
    }

    @Test
    void employeeCrud() throws Exception {
        String code = "TESTEMP-" + System.nanoTime();
        MvcResult created = call("/api/v1/employees",
                Map.of("code", code, "firstName", "Test",
                        "lastName", "Employee", "active", "true"), 200);
        long empId = Long.parseLong(created.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        assertTrue(empId > 0);

        var detail = employees.detail(empId);
        assertEquals("Test Employee", detail.get("name"));

        // duplicate code rejected
        call("/api/v1/employees",
                Map.of("code", code, "firstName", "X",
                        "lastName", "Y"), 409);

        // blank name rejected
        call("/api/v1/employees",
                Map.of("firstName", "", "lastName", ""), 400);
    }

    @Test
    void appointmentLifecycle() throws Exception {
        // create appointment
        String code = "TESTEMP-" + System.nanoTime();
        call("/api/v1/employees",
                Map.of("code", code, "firstName", "Appt",
                        "lastName", "Test"), 200);
        var rows = employees.list(code, 10);
        long empId = (Long) rows.get(0).get("id");

        // need a customer
        MvcResult cust = call("/api/v1/customers",
                Map.of("customerKind", "business",
                        "companyName", "APPT TEST " + System.nanoTime()),
                201);
        long custId = Long.parseLong(cust.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));

        MvcResult appt = call("/api/v1/appointments",
                Map.of("customerId", String.valueOf(custId),
                        "employeeId", String.valueOf(empId),
                        "startsAt", "2026-12-15T10:00:00",
                        "minutes", "60"), 200);
        long apptId = Long.parseLong(appt.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        assertTrue(apptId > 0);

        // cancel
        call("/api/v1/appointments/" + apptId + "/cancel",
                Map.of(), 200);
    }

    @Test
    void pagesRender() throws Exception {
        mvc.perform(get("/employees")).andExpect(status().isOk());
        mvc.perform(get("/employees/new")).andExpect(status().isOk());
        mvc.perform(get("/appointments")).andExpect(status().isOk());
    }
}
package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.Map;
import net.errs.internal.employees.EmployeesService;
import net.errs.engine.ErrsException;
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

    /** QA-6 round: garbage edge inputs rejected with 400, never raw
     *  SQLException -> Invariant 500 (hire date), FK references
     *  (punch/appointment), and the portable-vs-MySQL filter divergences
     *  (employeeId/apDate bound raw against BIGINT/DATE slots). */
    @Test
    void invalidEdgeInputsRejectedWith400() throws Exception {
        // F9: garbage hire date rejected at the edge (was 500 via MySQL 1292)
        call("/api/v1/employees",
                Map.of("code", "QA6BAD-" + System.nanoTime(),
                        "firstName", "Bad", "lastName", "Date",
                        "hireDate", "not-a-date"), 400);

        // F7-family: punch with a nonexistent work order (was 500 via FK)
        String code = "QA6PUNCH-" + System.nanoTime();
        call("/api/v1/employees",
                Map.of("code", code, "firstName", "Punch",
                        "lastName", "Test"), 200);
        long empId = (Long) employees.list(code, 10).get(0).get("id");
        ErrsException.Validation woEx = assertThrows(
                ErrsException.Validation.class,
                () -> employees.punch(empId, "in", 999_999_999L));
        assertTrue(woEx.getMessage().contains("work order"),
                woEx.getMessage());
        // nonexistent employee on punch (was 500 via FK)
        ErrsException.Validation empEx = assertThrows(
                ErrsException.Validation.class,
                () -> employees.punch(999_999_999L, "in", null));
        assertTrue(empEx.getMessage().contains("employee"),
                empEx.getMessage());

        // F7-family: appointment with nonexistent customer/employee
        call("/api/v1/appointments",
                Map.of("customerId", "999999999",
                        "startsAt", "2026-12-20T09:00"), 400);
        MvcResult cust = call("/api/v1/customers",
                Map.of("customerKind", "business",
                        "companyName", "QA6 APPT " + System.nanoTime()), 201);
        long custId = Long.parseLong(cust.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        call("/api/v1/appointments",
                Map.of("customerId", String.valueOf(custId),
                        "employeeId", "999999999",
                        "startsAt", "2026-12-20T09:00"), 400);

        // F7-family: update with a nonexistent employee (was 500 via FK)
        MvcResult appt = call("/api/v1/appointments",
                Map.of("customerId", String.valueOf(custId),
                        "employeeId", String.valueOf(empId),
                        "startsAt", "2026-12-22T09:00"), 200);
        long apptId = Long.parseLong(appt.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        ErrsException.Validation upEx = assertThrows(
                ErrsException.Validation.class,
                () -> employees.updateAppointment(apptId,
                        Map.of("customerId", String.valueOf(custId),
                                "employeeId", "999999999",
                                "startsAt", "2026-12-23T09:00")));
        assertTrue(upEx.getMessage().contains("employee"),
                upEx.getMessage());

        // F8: garbage page filters rejected (500 on H2, silent on MySQL)
        mvc.perform(get("/appointments?employeeId=abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/appointments?apDate=not-a-date"))
                .andExpect(status().isBadRequest());
    }
}
package net.errs.internal.employees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Appointments runs on the shared list grid: 200 + grid model shape +
 *  legacy schedule filter, range and sort assertions (campaign: unified
 *  list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EmployeesAppointmentsGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    EmployeesService employees;
    @Autowired
    javax.sql.DataSource ds;

    private long customer(String run) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO customers (company_name)"
                     + " VALUES (?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "Grid Appt Cust " + run);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long anyEmployee() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MIN(employee_id) FROM employees");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private void appointment(long customerId, Long employeeId,
                             String startsAt, String minutes)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO appointments (shop_id, customer_id,"
                     + " assigned_employee_id, starts_at,"
                     + " expected_minutes, status, notes)"
                     + " VALUES (363, ?, ?, ?, ?, 'scheduled',"
                     + " 'grid fixture')")) {
            ps.setLong(1, customerId);
            if (employeeId == null) {
                ps.setNull(2, java.sql.Types.BIGINT);
            } else {
                ps.setLong(2, employeeId);
            }
            ps.setString(3, startsAt);
            if (minutes == null) {
                ps.setNull(4, java.sql.Types.INTEGER);
            } else {
                ps.setInt(4, Integer.parseInt(minutes));
            }
            ps.executeUpdate();
        }
    }

    private void cleanup(long customerId, String run) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM appointments WHERE customer_id = ?")) {
            ps.setLong(1, customerId);
            ps.executeUpdate();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM customers WHERE company_name = ?")) {
            ps.setString(1, "Grid Appt Cust " + run);
            ps.executeUpdate();
        }
    }

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/appointments"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        assertTrue(html.contains("Add New Customer"),
                "the legacy customer-create link must survive the port");
        assertTrue(html.contains("Select Customer for New Appointment"),
                "the legacy customer picker stage must survive the port");
        var model = res.getModelAndView().getModel();
        assertEquals(7, ((java.util.List<?>) model.get("columns")).size(),
                "seven grid columns are defined");
        assertEquals("startsAt:desc",
                ((net.errs.common.web.ListGrid.Sort) model.get("sort"))
                        .value(),
                "the schedule must open newest-first");
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void scheduleFiltersRangesAndSortsApply() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long customerId = customer(run);
        long employeeId = anyEmployee();
        appointment(customerId, employeeId, "2024-06-15 09:00:00", "60");
        appointment(customerId, null, "2024-06-16 14:30:00", null);
        try {
            var filtered = employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run));
            assertEquals(2, filtered.total(),
                    "the customer filter must match the fixture literally");

            var q = employees.appointmentPage(1, 500,
                    Map.of("q", "Grid Appt Cust " + run));
            assertEquals(2, q.total(),
                    "the customer search must match the fixture");

            // Legacy frmAppEmpSch filters.
            assertEquals(1, employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "apDate", "2024-06-15")).total(),
                    "the appointment-date filter must match one fixture");
            assertEquals(0, employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "apDate", "2024-06-17")).total(),
                    "a date without an appointment must drop out");
            assertEquals(1, employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "employeeId", String.valueOf(employeeId)))
                    .total(),
                    "the employee filter must match the assigned fixture");

            // Inclusive minutes range; the null-minutes row stays null.
            var ranged = employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "f_minutesMin", "60", "f_minutesMax", "60"));
            assertEquals(1, ranged.total(),
                    "the inclusive minutes range must contain the fixture");
            assertTrue(ranged.items().get(0).minutes() == 60);
            var unassigned = employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "apDate", "2024-06-16"));
            assertTrue(unassigned.items().get(0).minutes() == null,
                    "null expected minutes must stay null, never zero");

            var asc = employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "order", "startsAt:asc"));
            assertTrue(asc.items().get(0).startsAt()
                    .startsWith("2024-06-15 09"),
                    "startsAt:asc must sort the fixtures oldest-first");
            var desc = employees.appointmentPage(1, 500,
                    Map.of("f_customer", "Grid Appt Cust " + run,
                            "order", "startsAt:desc"));
            assertTrue(desc.items().get(0).startsAt()
                    .startsWith("2024-06-16 14"),
                    "startsAt:desc must sort the fixtures newest-first");
        } finally {
            cleanup(customerId, run);
        }
    }
}
package net.errs.internal.employees;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Employees and Appointments (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1")
public class EmployeesApiController {

    private final EmployeesService employees;

    public EmployeesApiController(EmployeesService employees) {
        this.employees = employees;
    }

    @GetMapping("/employees")
    public Map<String, Object> list(
            @RequestParam(required = false) String q) {
        return Map.of("rows", employees.list(q, 500));
    }

    @GetMapping("/employees/{id}")
    public Map<String, Object> detail(@PathVariable long id) {
        return employees.detail(id);
    }

    @PostMapping("/employees")
    public Map<String, Object> save(
            @RequestBody Map<String, String> b) {
        long id = employees.saveEmployee(b);
        return Map.of("employeeId", id);
    }

    @PostMapping("/appointments")
    public Map<String, Object> createAppointment(
            @RequestBody Map<String, String> b) {
        long id = employees.createAppointment(b);
        return Map.of("appointmentId", id);
    }

    @PostMapping("/appointments/{id}/cancel")
    public Map<String, Object> cancelAppointment(
            @PathVariable long id) {
        employees.cancelAppointment(id);
        return Map.of("cancelled", id);
    }
}
package net.errs.internal.employees;

import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Employees and appointments pages. */
@Controller
public class EmployeesPageController implements NavMenuContributor {

    private final EmployeesService employees;

    public EmployeesPageController(EmployeesService employees) {
        this.employees = employees;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Employees", List.of(
                new NavItem("Employee Maintenance", "/employees"),
                new NavItem("Appointments", "/appointments")));
    }

    @GetMapping("/employees")
    public String list(@RequestParam(required = false) String q,
                       Model model) {
        model.addAttribute("rows", employees.list(q, 200));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "Employees");
        return "internal/pages/employees/list";
    }

    @GetMapping("/employees/new")
    public String form(Model model) {
        model.addAttribute("title", "New Employee");
        return "internal/pages/employees/form";
    }

    @PostMapping("/employees")
    public String save(@RequestParam Map<String, String> form) {
        employees.saveEmployee(form);
        return "redirect:/employees";
    }

    @GetMapping("/employees/{id}")
    public String detail(@PathVariable long id, Model model) {
        employees.detail(id).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("title", "Employee " + id);
        return "internal/pages/employees/detail";
    }

    @GetMapping("/employees/{id}/edit")
    public String edit(@PathVariable long id, Model model) {
        employees.detail(id).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("employeeId", id);
        model.addAttribute("title", "Edit Employee");
        return "internal/pages/employees/form";
    }

    @GetMapping("/appointments")
    public String appointments(@RequestParam(required = false) String q,
                               @RequestParam(required = false)
                               Long customerId,
                               Model model) {
        model.addAttribute("rows", employees.listAppointments(q, 200));
        model.addAttribute("employees", employees.list("", 100));
        model.addAttribute("customers", employees.customerSearch(q, 50));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("customerId", customerId);
        model.addAttribute("title", "Appointments");
        return "internal/pages/employees/appointments";
    }

    @PostMapping("/appointments")
    public String createAppointment(
            @RequestParam Map<String, String> form) {
        employees.createAppointment(form);
        return "redirect:/appointments";
    }

    @PostMapping("/appointments/{id}/cancel")
    public String cancelAppointment(@PathVariable long id) {
        employees.cancelAppointment(id);
        return "redirect:/appointments";
    }
}
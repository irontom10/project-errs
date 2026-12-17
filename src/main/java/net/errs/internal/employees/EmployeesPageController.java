package net.errs.internal.employees;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.engine.ErrsException;
import net.errs.internal.util.Boundary;
import net.errs.internal.workorder.WorkOrderViewService;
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
    private final WorkOrderViewService wo;

    public EmployeesPageController(EmployeesService employees,
                                   WorkOrderViewService wo) {
        this.employees = employees;
        this.wo = wo;
    }

    @Override
    public NavMenu menu() {
        // legacy Employees menu: Employee Maintenance (appointments live
        // under Work Orders/Estimates in the legacy app)
        return new NavMenu("Employees", List.of(
                new NavItem("Employee Maintenance", "/employees")));
    }

    @GetMapping("/employees")
    public String list(@RequestParam Map<String, String> form,
                       Model model) {
        var columns = EmployeesService.listColumns();
        var result = employees.gridPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "name"));
        model.addAttribute("form", form);
        model.addAttribute("title", "Employees");
        return "internal/pages/employees/list";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
        }
    }

    @GetMapping("/employees/new")
    public String form(Model model) {
        model.addAttribute("title", "New Employee");
        model.addAttribute("payTypes", employees.payTypeOptions());
        return "internal/pages/employees/form";
    }

    @PostMapping("/employees")
    public String save(@RequestParam Map<String, String> form) {
        employees.saveEmployee(form);
        return "redirect:/employees";
    }

    // legacy frmEmpEditPunch: edit a punch row's notes
    @PostMapping("/employees/{id}/punch/{entryId}")
    public String editPunch(@PathVariable long id,
                            @PathVariable long entryId,
                            @RequestParam Map<String, String> form) {
        employees.updatePunchNotes(id, entryId, form.get("notes"));
        return "redirect:/employees/" + id;
    }

    // legacy frmEmpClockInOut / frmEmpClockInOutWO: punch in/out
    @PostMapping("/employees/{id}/punch")
    public String punch(@PathVariable long id,
                        @RequestParam Map<String, String> form) {
        Long woId = null;
        String w = form.get("workOrderId");
        if (w != null && !w.isBlank()) {
            woId = Boundary.id(w, "workOrderId");
        }
        employees.punch(id, form.getOrDefault("kind", "in"), woId);
        return "redirect:/employees/" + id;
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
        model.addAttribute("payTypes", employees.payTypeOptions());
        model.addAttribute("title", "Edit Employee");
        return "internal/pages/employees/form";
    }

    @GetMapping("/appointments")
    public String appointments(@RequestParam Map<String, String> form,
                               Model model) {
        var columns = EmployeesService.appointmentColumns();
        // The legacy schedule view opens newest-first.
        var f = new LinkedHashMap<>(form);
        f.putIfAbsent("order", "startsAt:desc");
        var result = employees.appointmentPage(
                pageNumber(f.get("page"), 1),
                pageNumber(f.get("size"), 50), f);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(f, columns, "startsAt"));
        model.addAttribute("form", f);
        String q = f.get("q") == null ? "" : f.get("q");
        model.addAttribute("employees", employees.list("", 100));
        model.addAttribute("customers", employees.customerSearch(q, 50));
        Long customerId = Boundary.idOrNull(f.get("customerId"),
                "customerId");
        model.addAttribute("customerId", customerId);
        if (customerId != null) {
            model.addAttribute("vehicles", wo.vehiclesOf(customerId));
        }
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

    /** Legacy frmAppointmentEdit: edit a scheduled appointment. */
    @GetMapping("/appointments/{id:\\d+}/edit")
    public String editAppointment(@PathVariable long id, Model model) {
        Map<String, Object> appt = employees.getAppointment(id);
        model.addAttribute("appt", appt);
        model.addAttribute("employees", employees.list("", 100));
        long customerId = ((Number) appt.get("customerId")).longValue();
        model.addAttribute("customerId", customerId);
        model.addAttribute("vehicles", wo.vehiclesOf(customerId));
        model.addAttribute("title", "Edit Appointment");
        return "internal/pages/employees/appointments-edit";
    }

    /** Legacy frmAppointmentsDateChange: reschedule via the edit form. */
    @PostMapping("/appointments/{id:\\d+}")
    public String updateAppointment(@PathVariable long id,
                                    @RequestParam Map<String, String> form) {
        employees.updateAppointment(id, form);
        return "redirect:/appointments";
    }
}
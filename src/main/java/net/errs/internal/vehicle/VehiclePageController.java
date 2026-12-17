package net.errs.internal.vehicle;

import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Vehicle pages: global search, per-customer list, detail with
 *  ownership history, service history and preventive maintenance. */
@Controller
public class VehiclePageController {

    private final VehicleService vehicles;
    private final net.errs.internal.customer.CustomerService customers;

    private final net.errs.internal.system.RecordNavService recordNav;

    public VehiclePageController(VehicleService vehicles,
                                 net.errs.internal.customer.CustomerService
                                         customers,
                                 net.errs.internal.system.RecordNavService recordNav) {
        this.vehicles = vehicles;
        this.customers = customers;
        this.recordNav = recordNav;
    }

    @GetMapping("/vehicles")
    public String search(@RequestParam Map<String, String> form,
                         Model model) {
        shell(model, "Vehicle Search");
        grid(model, null, form);
        return "internal/pages/vehicle/list";
    }

    @GetMapping("/customers/{cid}/vehicles")
    public String byCustomer(@PathVariable long cid,
                             @RequestParam Map<String, String> form,
                             Model model) {
        var customer = customers.get(cid);
        // Business identifier in the title, never the internal PK.
        shell(model, "Vehicles of customer " + (customer.company().isBlank()
                ? (customer.first() + " " + customer.last()).trim()
                : customer.company()));
        model.addAttribute("customer", customer);
        model.addAttribute("cid", cid);
        grid(model, cid, form);
        return "internal/pages/vehicle/list";
    }

    /** Shared grid model for both vehicle list modes (live form,
     *  columns, sort, pagination and retained filters). */
    private void grid(Model model, Long customerId,
                      Map<String, String> form) {
        var columns = VehicleService.listColumns();
        var result = vehicles.gridPage(customerId,
                pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "unit"));
        model.addAttribute("form", form);
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
        }
    }

    private void shell(Model model, String title) {
        model.addAttribute("title", title);
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
    }

    @GetMapping("/vehicles/{id}")
    public String detail(@PathVariable long id, Model model) {
        var vehicle = vehicles.get(id);
        // frmPrevRec parity: Previous/Next record navigation.
        var recNav = recordNav.nav("vehicles", id);
        model.addAttribute("recPrev", recNav.prevId());
        model.addAttribute("recNext", recNav.nextId());
        model.addAttribute("recBase", "/vehicles");

        model.addAttribute("vehicle", vehicle);
        model.addAttribute("links", vehicles.links(id));
        model.addAttribute("history", vehicles.serviceHistory(id));
        model.addAttribute("reminders", vehicles.reminders(id));
        // Business identifier in the title, never the internal PK.
        String label = vehicle.unit().isBlank()
                ? (vehicle.make() + " " + vehicle.model()).trim()
                : vehicle.unit();
        model.addAttribute("title",
                "Vehicle " + (label.isEmpty() ? "detail" : label));
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vehicle/detail";
    }

    @PostMapping("/vehicles")
    public String create(@RequestParam Map<String, String> form) {
        // QA-8: atomic create + optional owner link — a rejected link
        // (unknown customer, garbage date) no longer leaves an orphan
        // vehicle behind
        long id = vehicles.createWithOwner(form);
        return "redirect:/vehicles/" + id;
    }

    @PostMapping("/vehicles/{id}")
    public String update(@PathVariable long id,
                         @RequestParam Map<String, String> form) {
        vehicles.update(id, form);
        return "redirect:/vehicles/" + id;
    }

    @PostMapping("/vehicles/{id}/links")
    public String addLink(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        long customerId = Boundary.id(form.get("customerId"),
                "customerId");
        vehicles.addLink(id, customerId,
                form.getOrDefault("kind", "owner"),
                form.get("from"), form.get("until"));
        return "redirect:/vehicles/" + id;
    }

    // legacy frmVehicleTransfer: end valid links + open owner link
    @PostMapping("/vehicles/{id}/transfer")
    public String transfer(@PathVariable long id,
                           @RequestParam Map<String, String> form) {
        vehicles.transfer(id,
                Boundary.id(form.get("customerId"), "customerId"),
                form.get("from"));
        return "redirect:/vehicles/" + id;
    }

    @PostMapping("/vehicles/{id}/links/{linkId}/end")
    public String endLink(@PathVariable long id, @PathVariable long linkId,
                          @RequestParam String until) {
        // QA-8/F14: scoped to the path asset — a foreign or unknown
        // link is a 404, never a silent no-op or cross-asset write
        vehicles.endLink(id, linkId, until);
        return "redirect:/vehicles/" + id;
    }
}
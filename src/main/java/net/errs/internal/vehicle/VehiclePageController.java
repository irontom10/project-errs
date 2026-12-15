package net.errs.internal.vehicle;

import java.util.List;
import java.util.Map;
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

    public VehiclePageController(VehicleService vehicles,
                                 net.errs.internal.customer.CustomerService
                                         customers) {
        this.vehicles = vehicles;
        this.customers = customers;
    }

    @GetMapping("/vehicles")
    public String search(@RequestParam(required = false) String q,
                         @RequestParam(defaultValue = "0") int page,
                         Model model) {
        int size = 25;
        long pages = Math.max(1L, (vehicles.count(q) + size - 1) / size);
        page = (int) Math.max(0L, Math.min((long) page, pages - 1));
        model.addAttribute("rows", vehicles.search(q, page, size));
        model.addAttribute("pages", pages);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("page", page);
        model.addAttribute("title", "Vehicle Search");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vehicle/list";
    }

    @GetMapping("/customers/{cid}/vehicles")
    public String byCustomer(@PathVariable long cid,
                             @RequestParam(defaultValue = "0") int page,
                             Model model) {
        int size = 25;
        model.addAttribute("customer", customers.get(cid));
        long pages = Math.max(1L, (vehicles.countByCustomer(cid) + size - 1) / size);
        page = (int) Math.max(0L, Math.min((long) page, pages - 1));
        model.addAttribute("rows", vehicles.byCustomer(cid, page, size));
        model.addAttribute("page", page);
        model.addAttribute("pages", pages);
        model.addAttribute("cid", cid);
        model.addAttribute("title", "Vehicles of customer " + cid);
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vehicle/list";
    }

    @GetMapping("/vehicles/{id}")
    public String detail(@PathVariable long id, Model model) {
        model.addAttribute("vehicle", vehicles.get(id));
        model.addAttribute("links", vehicles.links(id));
        model.addAttribute("history", vehicles.serviceHistory(id));
        model.addAttribute("reminders", vehicles.reminders(id));
        model.addAttribute("title", "Vehicle " + id);
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vehicle/detail";
    }

    @PostMapping("/vehicles")
    public String create(@RequestParam Map<String, String> form) {
        long id = vehicles.create(form);
        String cid = form.get("customerId");
        if (cid != null && !cid.isBlank()) {
            vehicles.addLink(id, Boundary.id(cid, "customerId"), "owner",
                    form.get("linkFrom"), null);
        }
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
        vehicles.endLink(linkId, until);
        return "redirect:/vehicles/" + id;
    }
}
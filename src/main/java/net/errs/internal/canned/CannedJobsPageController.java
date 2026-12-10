package net.errs.internal.canned;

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

/** Canned jobs pages. */
@Controller
public class CannedJobsPageController implements NavMenuContributor {

    private final CannedJobsService canned;

    public CannedJobsPageController(CannedJobsService canned) {
        this.canned = canned;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Canned Jobs", List.of(
                new NavItem("Canned Jobs Maintenance", "/canned"),
                new NavItem("New Canned Job", "/canned/new")));
    }

    @GetMapping("/canned")
    public String list(@RequestParam(required = false) String q,
                       Model model) {
        model.addAttribute("rows", canned.list(q, 200));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "Canned Jobs");
        return "internal/pages/canned/list";
    }

    @GetMapping("/canned/new")
    public String form(Model model) {
        model.addAttribute("title", "New Canned Job");
        return "internal/pages/canned/form";
    }

    @PostMapping("/canned")
    public String save(@RequestParam Map<String, String> form) {
        canned.saveCannedJob(form);
        return "redirect:/canned";
    }

    @GetMapping("/canned/{id}")
    public String detail(@PathVariable long id, Model model) {
        canned.detail(id).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("title", "Canned Job " + id);
        return "internal/pages/canned/detail";
    }

    @PostMapping("/canned/{id}/lines")
    public String addLine(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        canned.addLine(id, form);
        return "redirect:/canned/" + id;
    }

    @PostMapping("/canned/{id}/copy-to-wo")
    public String copyToWo(@PathVariable long id,
                           @RequestParam long woId) {
        canned.copyToWorkOrder(id, woId);
        return "redirect:/workorders/" + woId;
    }
}
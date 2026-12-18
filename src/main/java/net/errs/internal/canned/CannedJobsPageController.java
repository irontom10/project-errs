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

    private final net.errs.common.web.ShopContext shop;

    /** Read-only: the Select Canned Job window is keyed by work
     *  order, so it needs the WO's status (edit gate) and existence
     *  (404) from the work-order view surface. */
    private final net.errs.internal.workorder.WorkOrderViewService woView;

    public CannedJobsPageController(CannedJobsService canned,
            net.errs.common.web.ShopContext shop,
            net.errs.internal.workorder.WorkOrderViewService woView) {
        this.canned = canned;
        this.shop = shop;
        this.woView = woView;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Canned Jobs", List.of(
                new NavItem("Canned Jobs Maintenance", "/canned"),
                new NavItem("Canned Job List", "/canned/list"),
                new NavItem("New Canned Job", "/canned/new")));
    }

    /** Legacy Canned Jobs menu opens the maintenance splash
     * (vm/shots/menu2.png); the datasheet list lives at /canned/list. */
    @GetMapping("/canned")
    public String splash(Model model, jakarta.servlet.http.HttpSession session) {
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId",
                session.getAttribute("errs.user") == null
                        ? "dev" : String.valueOf(
                                session.getAttribute("errs.user")));
        model.addAttribute("shopPhone", shop.phone());
        // legacy frmCannedListDelete: pick a job to soft-delete
        model.addAttribute("jobs", canned.list("", 200));
        model.addAttribute("title", "Canned Jobs Maintenance");
        return "internal/pages/canned/splash";
    }

    @GetMapping("/canned/list")
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "active") String active,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       @RequestParam Map<String, String> form,
                       Model model) {
        var columns = CannedJobsService.listColumns();
        var result = canned.gridPage(q, active, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "name"));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("active", active);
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
        return "redirect:/canned/list";
    }

    @GetMapping("/canned/{id}")
    public String detail(@PathVariable long id,
            @RequestParam(required = false) Long imported,
            Model model) {
        canned.detail(id).forEach(
                (k, v) -> model.addAttribute(k, v));
        // legacy frmCannedConfirm: after a canned job is imported
        // (copied) onto a work order the conformation dialog shows
        // the matched vehicle fields (kb/15, corpus 'Canned Job
        // Conformation').
        model.addAttribute("importedWo", imported);
        model.addAttribute("title", "Canned Job " + id);
        return "internal/pages/canned/detail";
    }

    /** Legacy frmCannedPartsBlowUp / frmCannedLaborBlowUp. */
    @GetMapping("/canned/{id}/parts")
    public String blowUpParts(@PathVariable long id, Model model) {
        return blowUp(id, "part", model);
    }

    @GetMapping("/canned/{id}/labor")
    public String blowUpLabor(@PathVariable long id, Model model) {
        return blowUp(id, "labor", model);
    }

    private String blowUp(long id, String kind, Model model) {
        canned.blowUp(id, kind).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("title", "Canned "
                + ("part".equals(kind) ? "Parts" : "Labor")
                + " Blow-Up");
        return "internal/pages/canned/blowup";
    }

    @PostMapping("/canned/{id}/lines")
    public String addLine(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        canned.addLine(id, form);
        return "redirect:/canned/" + id;
    }

    // legacy frmCannedListDelete / frmCannedListSubDelete: soft-delete
    @PostMapping("/canned/delete")
    public String delete(@RequestParam long cannedJobId) {
        canned.deactivate(cannedJobId);
        return "redirect:/canned";
    }

    @PostMapping("/canned/{id}/copy-to-wo")
    public String copyToWo(@PathVariable long id,
                           @RequestParam long woId) {
        canned.copyToWorkOrder(id, woId);
        // legacy frmCannedConfirm conformation returns to the canned
        // job with the imported work order flagged.
        return "redirect:/canned/" + id + "?imported=" + woId;
    }

    /** Legacy frmCannedSelect (Select Canned Job window, capture
     *  vm/shots/select-canned-job-legacy.png): opened from the WO
     *  detail's Use Canned Job toolbar button. Search For filters
     *  the description (legacy txtFind predicate); the grid carries
     *  the legacy columns (code / description / name / equipment /
     *  parts total / labor total). */
    @GetMapping("/canned/select")
    public String select(@RequestParam long wo,
                         @RequestParam(required = false) String q,
                         Model model) {
        String status = woView.lineWindowStatus(wo);
        model.addAttribute("woId", wo);
        model.addAttribute("linesEditable",
                "open".equals(status) || "in_progress".equals(status)
                || "waiting".equals(status));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("rows", canned.selectRows(q, 500));
        model.addAttribute("title", "Select Canned Job");
        return "internal/pages/canned/select";
    }

    /** The Select Canned Job window's toolbar buttons (legacy
     *  cmdSave "Accept Canned Job" / cmdCannedDetail): Accept reuses
     *  the established apply surface (CannedJobsService
     *  .copyToWorkOrder) and returns to the work order; the detail
     *  button opens the picked job in the canned module. */
    @PostMapping("/canned/select")
    public String selectAction(@RequestParam long wo,
                               @RequestParam long cannedJobId,
                               @RequestParam(defaultValue = "accept")
                               String action) {
        if ("detail".equals(action)) {
            return "redirect:/canned/" + cannedJobId;
        }
        if (!"accept".equals(action)) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown canned select action: " + action);
        }
        canned.copyToWorkOrder(cannedJobId, wo);
        return "redirect:/workorders/" + wo;
    }
}
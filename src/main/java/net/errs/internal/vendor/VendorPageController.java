package net.errs.internal.vendor;

import java.util.List;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Vendor Maintenance pages (legacy Vendors menu): search grid with
 * engine-derived open balance, add/edit forms, detail with open bills,
 * payment history and the read-only vendor-part catalog.
 */
@Controller
public class VendorPageController implements NavMenuContributor {

    private final VendorService vendors;

    public VendorPageController(VendorService vendors) {
        this.vendors = vendors;
    }

    @Override
    public NavMenu menu() {
        // legacy Vendors menu: Vendor Maintenance + order form (PO);
        // AP surfaces live under Accounting Detail (kb/07 AP path)
        return new NavMenu("Vendors", List.of(
                new NavItem("Vendor Maintenance", "/vendors"),
                new NavItem("Purchase Orders", "/purchasing")));
    }

    @GetMapping("/vendors")
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       @RequestParam java.util.Map<String,String> form, Model model) {
        var columns = vendors.listColumns();
        var result = vendors.gridPage(q,page,size,form);
        model.addAttribute("rows",result.items());
        model.addAttribute("pagination",result);
        model.addAttribute("columns",columns);
        model.addAttribute("sort",net.errs.common.web.ListGrid.sort(form,columns,"id"));
        model.addAttribute("form",form);
        model.addAttribute("q",q == null ? "" : q);
        model.addAttribute("title","Vendor Maintenance");
        return "internal/pages/vendor/list";
    }

    @GetMapping("/vendors/new")
    public String formNew(Model model) {
        model.addAttribute("vendor", null);
        model.addAttribute("title", "Add Vendor");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vendor/form";
    }

    @PostMapping("/vendors")
    public String create(@RequestParam java.util.Map<String, String> form) {
        long id = vendors.create(form);
        return "redirect:/vendors/" + id;
    }

    @GetMapping("/vendors/{id}")
    public String detail(@PathVariable long id, Model model) {
        model.addAttribute("vendor", vendors.get(id));
        model.addAttribute("bills", vendors.bills(id));
        model.addAttribute("payments", vendors.payments(id));
        model.addAttribute("catalog", vendors.catalog(id));
        model.addAttribute("title", "Vendor " + id);
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vendor/detail";
    }

    @GetMapping("/vendors/{id}/edit")
    public String formEdit(@PathVariable long id, Model model) {
        model.addAttribute("vendor", vendors.get(id));
        model.addAttribute("title", "Edit Vendor " + id);
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/vendor/form";
    }

    @PostMapping("/vendors/{id}")
    public String update(@PathVariable long id,
                         @RequestParam java.util.Map<String, String> form) {
        vendors.update(id, form);
        return "redirect:/vendors/" + id;
    }
}
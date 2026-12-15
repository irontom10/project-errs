package net.errs.internal.parts;

import java.math.BigDecimal;
import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Page routes for parts pricing groups (legacy Parts group forms:
 * frmPartsGroups list, frmPartsGroupSub edit, frmPartsGroupsUpdateSub
 * save, BCD variants). Nav entry: Parts module.
 */
@Controller
public class PartGroupPageController {

    private final PartGroupService groups;
    private final NavRegistry nav;
    private final ShopContext shop;

    public PartGroupPageController(PartGroupService groups,
                                   NavRegistry nav, ShopContext shop) {
        this.groups = groups;
        this.nav = nav;
        this.shop = shop;
    }

    @GetMapping("/parts/groups")
    public String list(@RequestParam Map<String, String> form,
                       Model model) {
        shell(model);
        grid(model, form);
        model.addAttribute("title", "Parts Groups");
        return "internal/pages/parts/groups";
    }

    @GetMapping("/parts/groups/{id}")
    public String edit(@PathVariable String id, Model model) {
        shell(model);
        PartGroupService.GroupDetail g = groups.get(id);
        if (g == null) {
            model.addAttribute("error", "unknown group id " + id);
            grid(model, Map.of());
            model.addAttribute("title", "Parts Groups");
            return "internal/pages/parts/groups";
        }
        model.addAttribute("group", g);
        model.addAttribute("title", "Group " + id);
        return "internal/pages/parts/group-form";
    }

    /** Shared grid model for the group list (live form, columns, sort,
     *  pagination and retained filters). */
    private void grid(Model model, Map<String, String> form) {
        var columns = PartGroupService.listColumns();
        var result = groups.gridPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "description"));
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

    @PostMapping("/parts/groups")
    public String save(@RequestParam Map<String, String> form) {
        BigDecimal[] bands = new BigDecimal[15];
        for (int i = 0; i < 5; i++) {
            bands[i * 3] = dec(form.get("min" + (i + 1)));
            bands[i * 3 + 1] = dec(form.get("max" + (i + 1)));
            bands[i * 3 + 2] = dec(form.get("percent" + (i + 1)));
        }
        groups.save(form.get("groupId"), form.get("description"),
                form.get("updateFlag") != null,
                form.get("useMarkup") != null, bands,
                dec(form.get("bPrice")), dec(form.get("cPrice")),
                dec(form.get("dPrice")));
        return "redirect:/parts/groups";
    }

    @PostMapping("/parts/groups/{id}/delete")
    public String delete(@PathVariable String id) {
        groups.delete(id);
        return "redirect:/parts/groups";
    }

    private static BigDecimal dec(String s) {
        if (s == null || s.trim().isEmpty()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }
}

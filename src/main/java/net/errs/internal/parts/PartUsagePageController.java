package net.errs.internal.parts;

import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Page routes for parts catalog usage (legacy frmPartsUsageSub under
 * the Parts form: cboMake -> cboModel cascade over tblPartsCatUsage,
 * then Early/Late Year + Comments lines). ERRS equivalent: GET-driven
 * selects (no JS cascade) at /parts/usage.
 */
@Controller
public class PartUsagePageController {

    private final PartUsageService usage;
    private final NavRegistry nav;
    private final ShopContext shop;

    public PartUsagePageController(PartUsageService usage,
                                   NavRegistry nav, ShopContext shop) {
        this.usage = usage;
        this.nav = nav;
        this.shop = shop;
    }

    @GetMapping("/parts/usage")
    public String viewer(@RequestParam Map<String, String> form,
                         Model model2) {
        shell(model2);
        String make = form.get("make") == null ? "" : form.get("make").trim();
        String model = form.get("model") == null ? "" : form.get("model").trim();
        List<String> makes = usage.makes();
        model2.addAttribute("makes", makes);
        model2.addAttribute("make", make);
        model2.addAttribute("models",
                make.isEmpty() ? List.<String>of() : usage.models(make));
        model2.addAttribute("model", model);
        var columns = PartUsageService.usageColumns();
        var result = usage.gridPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model2.addAttribute("rows", result.items());
        model2.addAttribute("pagination", result);
        model2.addAttribute("columns", columns);
        model2.addAttribute("sort",
                ListGrid.sort(form, columns, "partNumber"));
        model2.addAttribute("form", form);
        model2.addAttribute("title", "Parts Usage");
        return "internal/pages/parts/usage";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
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

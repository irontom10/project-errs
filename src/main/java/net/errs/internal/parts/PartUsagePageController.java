package net.errs.internal.parts;

import java.util.List;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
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
    public String viewer(@RequestParam(required = false) String make,
                         @RequestParam(required = false) String model,
                         Model model2) {
        shell(model2);
        List<String> makes = usage.makes();
        model2.addAttribute("makes", makes);
        model2.addAttribute("make", make == null ? "" : make);
        model2.addAttribute("models",
                make == null || make.isEmpty()
                        ? List.<String>of() : usage.models(make));
        model2.addAttribute("model", model == null ? "" : model);
        model2.addAttribute("rows",
                make == null || make.isEmpty()
                        ? List.<PartUsageService.UsageRow>of()
                        : usage.lines(make, model));
        model2.addAttribute("title", "Parts Usage");
        return "internal/pages/parts/usage";
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }
}
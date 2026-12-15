package net.errs.internal.zipcode;

import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Page routes for the zip-code lookup manager (legacy frmZipCodes /
 * frmZipCodesSub under System -> System Utilities -> Edit Drop Down
 * Lists). Nav item lives in the System menu (closest ERRS position;
 * legacy path documented in kb/15).
 */
@Controller
public class ZipCodePageController {

    private final ZipCodeService zips;
    private final NavRegistry nav;
    private final ShopContext shop;

    public ZipCodePageController(ZipCodeService zips, NavRegistry nav,
                                 ShopContext shop) {
        this.zips = zips;
        this.nav = nav;
        this.shop = shop;
    }

    @GetMapping("/system/zip-codes")
    public String index(@RequestParam(required = false) String q,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "25") int size,
                        @RequestParam Map<String, String> form,
                        Model model) {
        shell(model);
        var columns = ZipCodeService.gridColumns();
        var result = zips.gridPage(q, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                ListGrid.sort(form, columns, "zip"));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "Zip Codes");
        return "internal/pages/system/zipcodes";
    }

    @PostMapping("/system/zip-codes")
    public String create(@RequestParam Map<String, String> form) {
        zips.create(form.get("zip"), form.get("city"),
                form.get("state"), form.get("stateName"));
        return "redirect:/system/zip-codes";
    }

    @PostMapping("/system/zip-codes/{id:\\d+}")
    public String update(@PathVariable long id,
                         @RequestParam Map<String, String> form) {
        zips.update(id, form.get("city"), form.get("state"),
                form.get("stateName"));
        return "redirect:/system/zip-codes";
    }

    @PostMapping("/system/zip-codes/{id:\\d+}/delete")
    public String delete(@PathVariable long id) {
        zips.delete(id);
        return "redirect:/system/zip-codes";
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }
}
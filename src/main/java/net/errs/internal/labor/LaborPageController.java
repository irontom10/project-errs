package net.errs.internal.labor;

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
 * Thymeleaf page routes for the Labor module. The page states the
 * legacy billing rule (LaborTotal = round_half_up(LaborRate x EstTime,
 * 2), kb/08 §2.2) — the engine performs that math at posting time;
 * these pages only maintain master data and display rates.
 */
@Controller
public class LaborPageController {

    private final LaborService labor;
    private final NavRegistry nav;
    private final ShopContext shop;

    public LaborPageController(LaborService labor, NavRegistry nav,
                               ShopContext shop) {
        this.labor = labor;
        this.nav = nav;
        this.shop = shop;
    }

    @GetMapping("/labor")
    public String codes(@RequestParam(required = false) String q,
                        @RequestParam(required = false) String title,
                        @RequestParam(required = false) String track,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "50") int size,
                        @RequestParam(required = false) Long wo,
                        Model model) {
        shell(model);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("titleQ", title == null ? "" : title);
        model.addAttribute("track", track == null ? "" : track);
        model.addAttribute("tracks", labor.tracks());
        model.addAttribute("wo", wo);
        model.addAttribute("rows",
                labor.codes(q, title, track, page, size));
        return "internal/pages/labor/codes";
    }

    @PostMapping("/labor/codes")
    public String createCode(@RequestParam String code,
                             @RequestParam String title,
                             @RequestParam(required = false)
                             String description,
                             @RequestParam(required = false)
                             String defaultHours,
                             @RequestParam(required = false) String taxable,
                             @RequestParam(required = false) String active) {
        labor.createCode(new LaborService.CodeRequest(code, title,
                description, dec(defaultHours), taxable != null,
                "on".equals(active)));
        return "redirect:/labor";
    }

    // ---- labor track types (legacy frmLaborTrackTypes list +
    //      frmAddLaborTrackType "Add Labor Track Type") ----

    @GetMapping("/labor/tracks")
    public String tracks(@RequestParam java.util.Map<String, String> form,
                         Model model) {
        shell(model);
        var columns = LaborService.trackColumns();
        var result = labor.trackPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "description"));
        model.addAttribute("form", form);
        model.addAttribute("title", "Labor Track Types");
        return "internal/pages/labor/tracks";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
        }
    }

    @PostMapping("/labor/tracks")
    public String addTrack(@RequestParam String trackId,
                           @RequestParam(required = false)
                           String description) {
        labor.addTrack(trackId, description);
        return "redirect:/labor/tracks";
    }

    @GetMapping("/labor/{id:\\d+}")
    public String editCode(@PathVariable long id, Model model) {
        shell(model);
        LaborService.CodeRow code = labor.code(id);
        if (code == null) {
            throw new ErrsException.NotFound(
                    "unknown labor code id " + id);
        }
        model.addAttribute("code", code);
        return "internal/pages/labor/codeform";
    }

    @PostMapping("/labor/{id:\\d+}")
    public String updateCode(@PathVariable long id,
                             @RequestParam String code,
                             @RequestParam String title,
                             @RequestParam(required = false)
                             String description,
                             @RequestParam(required = false)
                             String defaultHours,
                             @RequestParam(required = false) String taxable,
                             @RequestParam(required = false) String active) {
        labor.updateCode(id, new LaborService.CodeRequest(code, title,
                description, dec(defaultHours), taxable != null,
                "on".equals(active)));
        return "redirect:/labor";
    }

    @GetMapping("/labor/prices")
    public String prices(@RequestParam(required = false) String q,
                         @RequestParam(defaultValue = "1") int page,
                         @RequestParam(defaultValue = "50") int size,
                         Model model) {
        shell(model);
        model.addAttribute("q", q == null ? "" : q);
        int limit = Math.min(500, Math.max(1, size));
        int current = Math.max(1, page);
        var rows = labor.priceRows(q, current, limit, true);
        model.addAttribute("rows", rows.subList(0, Math.min(limit, rows.size())));
        model.addAttribute("page", current);
        model.addAttribute("size", limit);
        model.addAttribute("hasNext", rows.size() > limit);
        model.addAttribute("levels", labor.levels());
        model.addAttribute("codes", labor.allCodes());
        return "internal/pages/labor/prices";
    }

    @PostMapping("/labor/prices")
    public String putPrice(@RequestParam long laborCodeId,
                           @RequestParam String levelCode,
                           @RequestParam String hourlyRate) {
        labor.putPrice(laborCodeId, levelCode, dec(hourlyRate));
        return "redirect:/labor/prices";
    }

    @GetMapping("/labor/employees")
    public String employees(@RequestParam java.util.Map<String, String> form,
                            Model model) {
        shell(model);
        var columns = LaborService.employeeColumns();
        var result = labor.employeePage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "employee"));
        model.addAttribute("form", form);
        model.addAttribute("levels", labor.levels());
        return "internal/pages/labor/employees";
    }

    private static java.math.BigDecimal dec(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(v.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("invalid number: " + v);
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
package net.errs.internal.labor;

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
    public String codes(@RequestParam Map<String, String> form,
                        Model model) {
        shell(model);
        var columns = LaborService.codeColumns();
        var result = labor.codePage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "code"));
        model.addAttribute("form", form);
        model.addAttribute("tracks", labor.tracks());
        model.addAttribute("wo", form.get("wo"));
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
                             @RequestParam(required = false) String active,
                             @RequestParam(required = false) String track) {
        labor.createCode(new LaborService.CodeRequest(code, title,
                description, dec(defaultHours), taxable != null,
                "on".equals(active), track));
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
        model.addAttribute("tracks", labor.tracks());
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
                             @RequestParam(required = false) String active,
                             @RequestParam(required = false) String track) {
        labor.updateCode(id, new LaborService.CodeRequest(code, title,
                description, dec(defaultHours), taxable != null,
                "on".equals(active), track));
        return "redirect:/labor";
    }

    @GetMapping("/labor/prices")
    public String prices(@RequestParam java.util.Map<String, String> form,
                         Model model) {
        shell(model);
        var columns = LaborService.priceColumns();
        var result = labor.pricePage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "code"));
        model.addAttribute("form", form);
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

    /** frmCOMPartsLabor parity (round-8 wave G): the employee
     *  commission summary over the 0023 columns. Legacy filter row:
     *  cboEmpSum (employee, null = all) + txtEmpSumFrom/txtEmpSumTo
     *  (LCompDate Between; the parts side spans all periods —
     *  qryEmpComParts has no date predicate). Money is engine-computed
     *  in LaborService, never in the template. */
    @GetMapping("/labor/commissions")
    public String commissions(
            @RequestParam(required = false) Long employee,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            Model model) {
        shell(model);
        java.time.LocalDate f = parseDate("from", from);
        java.time.LocalDate t = parseDate("to", to);
        if (f != null && t != null && f.isAfter(t)) {
            throw new ErrsException.Validation(
                    "Between: the from date is after the to date");
        }
        model.addAttribute("summary",
                labor.commissionSummary(f, t, employee));
        model.addAttribute("employees", labor.employees());
        model.addAttribute("employee", employee);
        model.addAttribute("from", from == null ? "" : from.trim());
        model.addAttribute("to", to == null ? "" : to.trim());
        model.addAttribute("title", "Employee Commissions");
        return "internal/pages/labor/commissions";
    }

    private static java.time.LocalDate parseDate(String name,
                                                 String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(value.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ErrsException.Validation(
                    name + " must be a YYYY-MM-DD date");
        }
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
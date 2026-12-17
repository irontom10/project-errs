package net.errs.internal.reminders;

import java.time.LocalDate;
import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import net.errs.internal.workorder.WorkOrderViewService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Thymeleaf page routes for the Reminders module (legacy reminders feature:
 * frmCR* list/set views under "Work Orders/Estimates -> reminders" and
 * "Reports/Marketing -> reminders", plus frmInternalReminders employee
 * notes). Writes: legacy "Sent" flag (frmCRListSub) and instance
 * creation (frmCRCreate: customer search -> vehicle -> plan/dates/
 * mileage, mirroring the WO wizard's two-stage pattern).
 * Nav items are contributed by the WorkOrder/Report menu controllers at
 * the legacy menu positions (no separate dropdown).
 */
@Controller
public class ReminderPageController {

    private final ReminderService reminders;
    private final WorkOrderViewService wo;
    private final NavRegistry nav;
    private final ShopContext shop;
    private final net.errs.internal.labor.LaborService labor;

    public ReminderPageController(ReminderService reminders,
                                  WorkOrderViewService wo, NavRegistry nav,
                                  ShopContext shop,
                                  net.errs.internal.labor.LaborService labor) {
        this.reminders = reminders;
        this.wo = wo;
        this.nav = nav;
        this.shop = shop;
        this.labor = labor;
    }

    @GetMapping("/reminders")
    public String index(@RequestParam(required = false) String status,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "50") int size,
                        @RequestParam Map<String, String> form,
                        Model model) {
        shell(model);
        model.addAttribute("plans", reminders.plans());
        var columns = ReminderService.reminderColumns();
        var result = reminders.gridPage(status, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "due"));
        model.addAttribute("form", form);
        model.addAttribute("status", status == null ? "" : status);
        model.addAttribute("title", "Reminders");
        return "internal/pages/reminders/index";
    }

    @PostMapping("/reminders/{id:\\d+}/sent")
    public String markSent(@PathVariable long id) {
        reminders.markSent(id);
        return "redirect:/reminders";
    }

    /** Legacy frmCRCreate: find customer -> choose vehicle -> create. */
    @GetMapping("/reminders/new")
    public String createForm(@RequestParam(required = false) String q,
                             @RequestParam(required = false) Long customerId,
                             Model model) {
        shell(model);
        model.addAttribute("plans", reminders.plans());
        model.addAttribute("customers", wo.customerSearch(q, 50));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("customerId", customerId);
        if (customerId != null) {
            model.addAttribute("vehicles", wo.vehiclesOf(customerId));
        }
        model.addAttribute("title", "New Reminder");
        return "internal/pages/reminders/new";
    }

    @PostMapping("/reminders")
    public String create(@RequestParam Map<String, String> form) {
        long id = reminders.create(num(form.get("planId"), "plan required"),
                num(form.get("customerId"), null),
                num(form.get("assetId"), "vehicle required"),
                date(form.get("lastServiceAt")), date(form.get("nextDueOn")),
                num(form.get("nextDueMileage"), null));
        return "redirect:/reminders/" + id;
    }

    /** Legacy frmCRCreateLabor/frmCRLaborSel ("Custom Labor
     *  Reminders", corpus 12398-12445): labor-type picker (cboLaborID
     *  over the labor types) + Days/Miles/Run (cboRun), generating one
     *  reminder instance per linked vehicle. */
    @GetMapping("/reminders/labor")
    public String laborForm(@RequestParam(required = false) String q,
                            @RequestParam(required = false) Long customerId,
                            Model model) {
        shell(model);
        model.addAttribute("laborCodes", labor.allCodes());
        model.addAttribute("customers", wo.customerSearch(q, 50));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("customerId", customerId);
        model.addAttribute("title", "Custom Labor Reminders");
        return "internal/pages/reminders/labor";
    }

    @PostMapping("/reminders/labor")
    public String laborCreate(@RequestParam Map<String, String> form) {
        Long days = num(form.get("days"), null);
        Long miles = num(form.get("miles"), null);
        reminders.createLaborReminders(new ReminderService
                .LaborReminderRequest(
                num(form.get("laborCodeId"), "labor type required"),
                num(form.get("customerId"), "customer required"),
                days == null ? null : days.intValue(),
                miles == null ? null : miles.intValue(),
                Boolean.parseBoolean(form.get("run"))));
        return "redirect:/reminders";
    }

    /** Legacy frmCRViewSub: one instance with its Sent action. */
    @GetMapping("/reminders/{id:\\d+}")
    public String detail(@PathVariable long id, Model model) {
        shell(model);
        ReminderService.ReminderRow row = reminders.get(id);
        if (row == null) {
            throw new ErrsException.NotFound(
                    "unknown reminder id " + id + " for this shop");
        }
        model.addAttribute("reminder", row);
        model.addAttribute("title", "Reminder " + id);
        return "internal/pages/reminders/detail";
    }

    private static Long num(String s, Object fallback) {
        if (s == null || s.trim().isEmpty()) {
            if (fallback == null) {
                return null;
            }
            throw new ErrsException.Validation(String.valueOf(fallback));
        }
        try {
            return Long.valueOf(s.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("invalid number: " + s);
        }
    }

    private static LocalDate date(String s) {
        if (s == null || s.trim().isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (RuntimeException e) {
            throw new ErrsException.Validation("invalid date: " + s);
        }
    }

    @GetMapping("/reminders/internal")
    public String internal(@RequestParam(defaultValue = "1") int page,
                           @RequestParam(defaultValue = "50") int size,
                           @RequestParam Map<String, String> form,
                           Model model) {
        shell(model);
        var columns = ReminderService.internalColumns();
        var result = reminders.internalGridPage(page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "date"));
        model.addAttribute("form", form);
        model.addAttribute("title", "Internal Reminders");
        return "internal/pages/reminders/internal";
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }
}
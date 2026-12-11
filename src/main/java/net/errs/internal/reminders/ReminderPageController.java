package net.errs.internal.reminders;

import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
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
 * notes). Read-mostly: the only write reproduces the legacy "Sent" flag.
 * Nav items are contributed by the WorkOrder/Report menu controllers at
 * the legacy menu positions (no separate dropdown).
 */
@Controller
public class ReminderPageController {

    private final ReminderService reminders;
    private final NavRegistry nav;
    private final ShopContext shop;

    public ReminderPageController(ReminderService reminders, NavRegistry nav,
                                  ShopContext shop) {
        this.reminders = reminders;
        this.nav = nav;
        this.shop = shop;
    }

    @GetMapping("/reminders")
    public String index(@RequestParam(required = false) String status,
                        @RequestParam(defaultValue = "1") int page,
                        Model model) {
        shell(model);
        model.addAttribute("plans", reminders.plans());
        model.addAttribute("status", status == null ? "" : status);
        model.addAttribute("rows", reminders.reminders(status, page, 50));
        return "internal/pages/reminders/index";
    }

    @PostMapping("/reminders/{id:\\d+}/sent")
    public String markSent(@PathVariable long id) {
        reminders.markSent(id);
        return "redirect:/reminders";
    }

    @GetMapping("/reminders/internal")
    public String internal(Model model) {
        shell(model);
        model.addAttribute("rows", reminders.internal());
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
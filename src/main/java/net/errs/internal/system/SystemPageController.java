package net.errs.internal.system;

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

/** System/Admin pages: shop settings, user management. */
@Controller
public class SystemPageController implements NavMenuContributor {

    private final SystemService system;

    public SystemPageController(SystemService system) {
        this.system = system;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("System", List.of(
                new NavItem("Shop Settings", "/system/settings"),
                new NavItem("User Management", "/system/users")));
    }

    @GetMapping("/system")
    public String hub(Model model) {
        model.addAttribute("title", "System");
        return "internal/pages/system/hub";
    }

    @GetMapping("/system/settings")
    public String settings(Model model) {
        model.addAttribute("shop", system.shopSettings());
        model.addAttribute("title", "Shop Settings");
        return "internal/pages/system/settings";
    }

    @PostMapping("/system/settings")
    public String updateSettings(@RequestParam Map<String, String> form) {
        system.updateShopSettings(form);
        return "redirect:/system/settings";
    }

    @GetMapping("/system/users")
    public String users(Model model) {
        model.addAttribute("users", system.users());
        model.addAttribute("employees", system.employees());
        model.addAttribute("title", "User Management");
        return "internal/pages/system/users";
    }

    @PostMapping("/system/users")
    public String createUser(@RequestParam Map<String, String> form) {
        system.createUser(form.get("username"), form.get("password"),
                form.get("employeeId") == null || form.get("employeeId").isBlank()
                        ? null : Long.parseLong(form.get("employeeId")));
        return "redirect:/system/users";
    }

    @PostMapping("/system/users/{id}")
    public String updateUser(@PathVariable long id,
                             @RequestParam Map<String, String> form) {
        system.updateUser(id,
                Boolean.parseBoolean(form.get("active")),
                form.get("employeeId") == null || form.get("employeeId").isBlank()
                        ? null : Long.parseLong(form.get("employeeId")));
        return "redirect:/system/users";
    }
}
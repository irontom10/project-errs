package net.errs.internal.system;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.common.security.UserPermissions;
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
    private final UserPermissions permissions;

    public SystemPageController(SystemService system,
                                UserPermissions permissions) {
        this.system = system;
        this.permissions = permissions;
    }

    @Override
    public NavMenu menu() {
        // legacy System Utilities submenu (kb/07 live) includes Return to
        // Main Menu / Logout; data-utility items are infrastructure
        // (out-of-scope class)
        return new NavMenu("System", List.of(
                new NavItem("Shop Settings", "/system/settings"),
                new NavItem("System Information", "/system/info"),
                new NavItem("User Management", "/system/users"),
                new NavItem("Zip Codes", "/system/zip-codes"),
                new NavItem("Vehicle Catalog", "/system/vehicle-catalog"),
                new NavItem("Internal Reminders", "/reminders/internal"),
                new NavItem("Return to Main Menu", "/"),
                new NavItem("Logout", "/logout")));
    }

    @GetMapping("/system")
    public String hub(Model model) {
        model.addAttribute("title", "System");
        return "internal/pages/system/hub";
    }

    @GetMapping("/system/info")
    public String info(Model model) {
        Map<String, Object> info = system.systemInfo();
        model.addAttribute("shop", info);
        model.addAttribute("userCount", info.get("userCount"));
        model.addAttribute("migrationCount", info.get("migrationCount"));
        model.addAttribute("syncRunCount", info.get("syncRunCount"));
        model.addAttribute("title", "System Information");
        return "internal/pages/system/info";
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
        List<Map<String, Object>> users = system.users();
        Map<Long, java.util.Set<String>> perms = new LinkedHashMap<>();
        for (Map<String, Object> u : users) {
            perms.put(((Number) u.get("id")).longValue(),
                    permissions.allowedModules(((Number) u.get("id")).longValue()));
        }
        model.addAttribute("users", users);
        model.addAttribute("employees", system.employees());
        model.addAttribute("modules", permissions.modules());
        model.addAttribute("perms", perms);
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

    @PostMapping("/system/users/{id}/password")
    public String resetPassword(@PathVariable long id,
                                @RequestParam Map<String, String> form) {
        system.resetPassword(id, form.get("password"));
        return "redirect:/system/users";
    }

    /** Replace the user's module permission rows. The "unrestricted"
     *  checkbox clears all rows (legacy Owner semantics); otherwise the
     *  checked module keys are stored as allowed. */
    @PostMapping("/system/users/{id}/permissions")
    public String updatePermissions(
            @PathVariable long id,
            @RequestParam(name = "modules", required = false)
                    List<String> modules,
            @RequestParam(name = "unrestricted", required = false)
                    String unrestricted) {
        List<String> all = permissions.modules();
        if (unrestricted != null) {
            permissions.clearPermissions(id);
        } else {
            permissions.setPermissions(id, all,
                    modules == null ? List.of() : modules);
        }
        return "redirect:/system/users";
    }
}
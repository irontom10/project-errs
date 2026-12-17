package net.errs.internal.system;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.common.security.UserPermissions;
import net.errs.internal.util.Boundary;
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
    private final GroupsService groups;
    private final ScreenSortService screenSorts;

    public SystemPageController(SystemService system,
                                UserPermissions permissions,
                                GroupsService groups,
                                ScreenSortService screenSorts) {
        this.system = system;
        this.permissions = permissions;
        this.groups = groups;
        this.screenSorts = screenSorts;
    }

    @Override
    public NavMenu menu() {
        // legacy System Utilities submenu (kb/07 live) includes Return to
        // Main Menu / Logout; data-utility items are infrastructure
        // (out-of-scope class)
        return new NavMenu("System", List.of(
                new NavItem("System Utilities", "/system"),
                new NavItem("Attachment Manager", "/system/attachments"),
                new NavItem("Company Information", "/system/settings"),
                new NavItem("Pricing & Labor Rates", "/system/pricing"),
                new NavItem("System Information", "/system/info"),
                new NavItem("User Management", "/system/users"),
                new NavItem("Groups", "/system/groups"),
                new NavItem("Starting Numbers", "/system/starting-numbers"),
                new NavItem("Screen Sorts", "/system/screen-sorts"),
                new NavItem("Zip Codes", "/system/zip-codes"),
                new NavItem("Vehicle Catalog", "/system/vehicle-catalog"),
                new NavItem("Internal Reminders", "/reminders/internal"),
                new NavItem("Return to Main Menu", "/"),
                new NavItem("Logout", "/logout")));
    }

    @GetMapping("/system")
    public String hub(Model model) {
        model.addAttribute("title", "System Utilities");
        model.addAttribute("shop", system.shopSettings());
        return "internal/pages/system/hub";
    }

    @GetMapping("/system/data-utilities")
    public String dataUtilities(
            @RequestParam(defaultValue = "utilities") String tab,
            @org.springframework.security.core.annotation.AuthenticationPrincipal
            net.errs.common.security.DbUserDetailsService.AuthUser user,
            Model model) {
        // Tabbed A2K page: the legacy links plus the owner-only
        // database import/wipe operations (DataUtilityController POSTs).
        var tabs = new LinkedHashMap<String, String>();
        tabs.put("utilities", "Utilities");
        tabs.put("import", "Database Import");
        tabs.put("qb-import", "QB Import");
        tabs.put("wipe", "Database Wipe");
        tabs.put("restore", "Database Restore");
        model.addAttribute("tabs", tabs);
        model.addAttribute("tab", tabs.containsKey(tab) ? tab : "utilities");
        model.addAttribute("owner",
                user != null && permissions.allowedModules(user.userId()) == null);
        model.addAttribute("title", "Data Utilities");
        model.addAttribute("shop", system.shopSettings());
        return "internal/pages/system/data-utilities";
    }

    @GetMapping("/system/utilities-programs")
    public String utilitiesPrograms(Model model) {
        return submenu(model, "Utilities Programs", List.of(
                new NavItem("User Management", "/system/users"),
                new NavItem("Internal Reminders", "/reminders/internal"),
                new NavItem("Preferences Report", "/reports/view/preferences"),
                new NavItem("Un-Check Quick Books Export", "/system/qb-uncheck")));
    }

    @GetMapping("/system/dropdown-lists")
    public String dropdownLists(Model model) {
        return submenu(model, "Edit Drop Down Lists", List.of(
                new NavItem("Zip Codes", "/system/zip-codes"),
                new NavItem("Vehicle Catalog", "/system/vehicle-catalog"),
                new NavItem("Part Categories", "/parts/categories"),
                new NavItem("Part Groups", "/parts/groups"),
                new NavItem("Labor Track Types", "/labor/tracks")));
    }

    private String submenu(Model model, String title, List<NavItem> items) {
        model.addAttribute("title", title);
        model.addAttribute("shop", system.shopSettings());
        model.addAttribute("items", items);
        return "internal/pages/system/submenu";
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
    public String settings(@RequestParam(defaultValue = "company") String tab,
                           Model model) {
        var selected = ShopPreferences.tab(tab);
        var prefs = system.preferences("logo".equals(tab));
        model.addAttribute("shop", system.shopSettings());
        model.addAttribute("tabs", ShopPreferences.TABS);
        model.addAttribute("tab", selected);
        model.addAttribute("prefs", prefs.values());
        model.addAttribute("installed", prefs.installed());
        model.addAttribute("title", "Company Information");
        return "internal/pages/system/settings";
    }

    @PostMapping("/system/settings")
    public String updateSettings(@RequestParam Map<String, String> form) {
        String tab = form.get("tab");
        if (tab == null) { // retain the original identity-only form contract
            system.updateShopSettings(form);
            return "redirect:/system/settings?saved";
        }
        system.savePreferences(tab, form);
        return "redirect:/system/settings?tab=" + tab + "&saved";
    }

    @PostMapping("/system/settings/logo")
    public String uploadLogo(@RequestParam("logo")
            org.springframework.web.multipart.MultipartFile logo) throws java.io.IOException {
        if (logo.isEmpty() || logo.getSize() > 2_000_000)
            throw new net.errs.engine.ErrsException.Validation("Select a PNG or JPEG under 2 MB");
        system.saveLogo(logo.getBytes());
        return "redirect:/system/settings?tab=logo&saved";
    }

    @PostMapping("/system/settings/logo/remove")
    public String removeLogo() {
        system.saveLogo(null);
        return "redirect:/system/settings?tab=logo&saved";
    }

    @GetMapping("/system/users")
    public String users(@RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "50") int size,
                        @RequestParam Map<String, String> form,
                        @org.springframework.security.core.annotation
                                .AuthenticationPrincipal
                                net.errs.common.security
                                .DbUserDetailsService.AuthUser user,
                        Model model) {
        var columns = SystemService.userColumns();
        // frmScreenSorts parity: an explicit column click wins and is
        // persisted per user; otherwise the user's saved preference
        // (if any) is the grid's default sort. Anonymous visitors
        // keep the fixed default.
        Long userId = user == null ? null : user.userId();
        Map<String, String> gridForm = new LinkedHashMap<>(form);
        String explicit = form.getOrDefault("order",
                form.getOrDefault("sort", ""));
        if (!explicit.isBlank()) {
            var sort = net.errs.common.web.ListGrid.sort(form, columns,
                    "username");
            if (userId != null) {
                screenSorts.save(userId, "users", sort.key(),
                        sort.direction());
            }
            gridForm.put("order", sort.value());
        } else if (userId != null) {
            var saved = screenSorts.saved(userId, "users");
            if (saved.isPresent() && columns.stream().anyMatch(
                    c -> c.key().equals(saved.get().fieldKey()))) {
                gridForm.put("order", saved.get().fieldKey() + ":"
                        + saved.get().direction());
            }
        }
        var result = system.usersGridPage(page, size, gridForm);
        List<Map<String, Object>> users = result.items();
        // Per-user editor shows DIRECT rows only: group grants stay in
        // the group so a per-user save cannot silently materialize them.
        Map<Long, java.util.Set<String>> perms = new LinkedHashMap<>();
        Map<Long, java.util.Set<String>> viaGroups = new LinkedHashMap<>();
        for (Map<String, Object> u : users) {
            long id = ((Number) u.get("id")).longValue();
            perms.put(id, permissions.directModules(id));
            viaGroups.put(id, groups.groupKeys(id));
        }
        model.addAttribute("users", users);
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(gridForm, columns,
                        "username"));
        model.addAttribute("form", form);
        model.addAttribute("employees", system.employees());
        model.addAttribute("modules", permissions.modules());
        model.addAttribute("perms", perms);
        model.addAttribute("viaGroups", viaGroups);
        model.addAttribute("title", "User Management");
        return "internal/pages/system/users";
    }

    @PostMapping("/system/users")
    public String createUser(@RequestParam Map<String, String> form) {
        system.createUser(form.get("username"), form.get("password"),
                Boundary.idOrNull(form.get("employeeId"),
                        "employeeId"));
        return "redirect:/system/users";
    }

    @PostMapping("/system/users/{id}")
    public String updateUser(@PathVariable long id,
                             @RequestParam Map<String, String> form) {
        system.updateUser(id,
                Boolean.parseBoolean(form.get("active")),
                Boundary.idOrNull(form.get("employeeId"),
                        "employeeId"));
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
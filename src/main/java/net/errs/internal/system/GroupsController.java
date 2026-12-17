package net.errs.internal.system;

import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * frmAddGroups / frmSecSettings pages (round-8 lane): the group
 * manager — create/rename/delete groups, manage members, set the
 * inherited module keys. Owner-only like User Management (the
 * PermissionInterceptor gates /system/groups the same way as
 * /system/users).
 */
@Controller
public class GroupsController {

    private final GroupsService groups;
    private final ShopContext shop;

    public GroupsController(GroupsService groups, ShopContext shop) {
        this.groups = groups;
        this.shop = shop;
    }

    @GetMapping("/system/groups")
    public String page(Model model) {
        model.addAttribute("title", "Groups");
        model.addAttribute("shop", shop);
        model.addAttribute("rows", groups.listGroups());
        model.addAttribute("users", groups.shopUsers());
        model.addAttribute("knownKeys", groups.knownKeys());
        return "internal/pages/system/groups";
    }

    @PostMapping("/system/groups")
    public String create(@AuthenticationPrincipal AuthUser user,
                         @RequestParam(name = "name",
                                 required = false) String name) {
        bind(user, "POST", "/system/groups");
        long id = groups.createGroup(name);
        return "redirect:/system/groups?created=" + id;
    }

    @PostMapping("/system/groups/{id}")
    public String rename(@AuthenticationPrincipal AuthUser user,
                         @PathVariable("id") long id,
                         @RequestParam(name = "name",
                                 required = false) String name) {
        bind(user, "POST", "/system/groups/" + id);
        groups.renameGroup(id, name);
        return "redirect:/system/groups?renamed=" + id;
    }

    @PostMapping("/system/groups/{id}/delete")
    public String delete(@AuthenticationPrincipal AuthUser user,
                         @PathVariable("id") long id) {
        bind(user, "POST", "/system/groups/" + id + "/delete");
        groups.deleteGroup(id);
        return "redirect:/system/groups?deleted=" + id;
    }

    @PostMapping("/system/groups/{id}/members")
    public String addMember(@AuthenticationPrincipal AuthUser user,
                            @PathVariable("id") long id,
                            @RequestParam("userId") long userId) {
        bind(user, "POST", "/system/groups/" + id + "/members");
        groups.addMember(id, userId);
        return "redirect:/system/groups?member=" + id;
    }

    @PostMapping("/system/groups/{id}/members/{userId}/delete")
    public String removeMember(@AuthenticationPrincipal AuthUser user,
                               @PathVariable("id") long id,
                               @PathVariable("userId") long userId) {
        bind(user, "POST", "/system/groups/" + id + "/members/"
                + userId + "/delete");
        groups.removeMember(id, userId);
        return "redirect:/system/groups?member=" + id;
    }

    @PostMapping("/system/groups/{id}/permissions")
    public String permissions(@AuthenticationPrincipal AuthUser user,
                              @PathVariable("id") long id,
                              @RequestParam(name = "modules",
                                      required = false)
                                      java.util.List<String> modules) {
        bind(user, "POST", "/system/groups/" + id + "/permissions");
        groups.setGroupPermissions(id, groups.knownKeys(),
                modules == null ? java.util.List.of() : modules);
        return "redirect:/system/groups?perms=" + id;
    }
    private void bind(AuthUser user, String method, String path) {
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(),
                user == null ? 0 : user.userId(), method, path));
    }
}

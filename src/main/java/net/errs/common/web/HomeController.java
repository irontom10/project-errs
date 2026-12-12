package net.errs.common.web;

import jakarta.servlet.http.HttpSession;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavRegistry;
import java.util.List;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Owns the shell routes: main menu window, About dialog page, logout.
 * Module pages register their own dropdown items via NavMenuContributor.
 */
@Controller
public class HomeController {

    private final NavRegistry nav;
    private final ShopContext shop;

    public HomeController(NavRegistry nav, ShopContext shop) {
        this.nav = nav;
        this.shop = shop;
    }

    /** Fixed legacy File-menu items (shell-owned, always present). */
    public static final List<NavItem> FILE_ITEMS = List.of(
            new NavItem("About ERRS...", "/about"),
            new NavItem("Exit", "/logout"));

    @GetMapping("/")
    public String mainMenu(Model model, HttpSession session) {
        model.addAttribute("title", "ERRS Main Menu");
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", displayUser());
        model.addAttribute("shopPhone", shop.phone());
        return "internal/pages/home/mainmenu";
    }

    private String displayUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated()
                && auth.getPrincipal() instanceof AuthUser user) {
            return Long.toString(user.userId());
        }
        return "dev";
    }

    @GetMapping("/about")
    public String about(Model model) {
        model.addAttribute("title", "About ERRS");
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", displayUser());
        model.addAttribute("shopPhone", shop.phone());
        return "internal/pages/home/about";
    }

    @GetMapping("/logout")
    public String logout(Model model, HttpSession session) {
        session.invalidate();
        model.addAttribute("title", "ERRS");
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
        return "internal/pages/home/goodbye";
    }
}
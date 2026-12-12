package net.errs.common.web;

import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.internal.accounting.AccountingPageController;
import net.errs.internal.canned.CannedJobsPageController;
import net.errs.internal.system.SystemPageController;
import net.errs.internal.workorder.WorkOrderPageController;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Shared identity for the branded menu pages. Never trust a legacy
 * session label in place of the authenticated principal. */
@ControllerAdvice(assignableTypes = {HomeController.class,
        SystemPageController.class, WorkOrderPageController.class,
        CannedJobsPageController.class, AccountingPageController.class})
public class MenuBrandAdvice {
    public record Brand(String shopName, String phone, String userLabel) {}
    private final ShopContext shop;

    public MenuBrandAdvice(ShopContext shop) {
        this.shop = shop;
    }

    @ModelAttribute("menuBrand")
    public Brand menuBrand() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String user = auth != null && auth.isAuthenticated()
                && auth.getPrincipal() instanceof AuthUser u
                ? "User ID # " + u.userId() : "No authenticated user";
        return new Brand(shop.shopName(), shop.phone(), user);
    }
}

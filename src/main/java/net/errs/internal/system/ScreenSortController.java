package net.errs.internal.system;

import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * frmScreenSorts page (round-8 lane): per-user grid sort
 * preferences under System Utilities.
 */
@Controller
public class ScreenSortController {

    private final ScreenSortService sorts;
    private final ShopContext shop;

    public ScreenSortController(ScreenSortService sorts,
                                ShopContext shop) {
        this.sorts = sorts;
        this.shop = shop;
    }

    @GetMapping("/system/screen-sorts")
    public String page(@AuthenticationPrincipal AuthUser user,
                       Model model) {
        model.addAttribute("title", "Screen Sorts");
        model.addAttribute("shop", shop);
        model.addAttribute("grids", sorts.grids());
        model.addAttribute("saved", user == null
                ? java.util.List.<ScreenSortService.Pref>of()
                : sorts.all(user.userId()));
        return "internal/pages/system/screen-sorts";
    }

    @PostMapping("/system/screen-sorts")
    public String save(@AuthenticationPrincipal AuthUser user,
                       @RequestParam("gridKey") String gridKey,
                       @RequestParam("fieldKey") String fieldKey,
                       @RequestParam("direction") String direction) {
        if (user == null) {
            throw new net.errs.engine.ErrsException.State(
                    "Sign in to save a sort preference.");
        }
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(),
                user.userId(), "POST", "/system/screen-sorts"));
        sorts.save(user.userId(), gridKey, fieldKey, direction);
        return "redirect:/system/screen-sorts?saved=" + gridKey;
    }

    @PostMapping("/system/screen-sorts/reset")
    public String reset(@AuthenticationPrincipal AuthUser user,
                        @RequestParam("gridKey") String gridKey) {
        if (user == null) {
            throw new net.errs.engine.ErrsException.State(
                    "Sign in to reset a sort preference.");
        }
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(),
                user.userId(), "POST", "/system/screen-sorts/reset"));
        sorts.reset(user.userId(), gridKey);
        return "redirect:/system/screen-sorts?reset=" + gridKey;
    }
}

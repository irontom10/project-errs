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
 * frmStartWONumber page (round-8 lane): document-number setup
 * (legacy tblStartingNumbers). Owner surface next to User
 * Management / Groups.
 */
@Controller
public class StartingNumbersController {

    private final StartingNumbersService numbers;
    private final ShopContext shop;

    public StartingNumbersController(StartingNumbersService numbers,
                                     ShopContext shop) {
        this.numbers = numbers;
        this.shop = shop;
    }

    @GetMapping("/system/starting-numbers")
    public String page(Model model) {
        model.addAttribute("title", "Starting Numbers");
        model.addAttribute("shop", shop);
        model.addAttribute("rows", numbers.rows());
        return "internal/pages/system/starting-numbers";
    }

    @PostMapping("/system/starting-numbers")
    public String save(@AuthenticationPrincipal AuthUser user,
                       @RequestParam("kind") String kind,
                       @RequestParam("startValue") long startValue) {
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(),
                user == null ? 0 : user.userId(), "POST",
                "/system/starting-numbers"));
        numbers.set(kind, startValue);
        return "redirect:/system/starting-numbers?saved=" + kind;
    }
}

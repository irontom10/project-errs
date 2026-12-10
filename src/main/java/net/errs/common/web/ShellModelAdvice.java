package net.errs.common.web;

import java.util.List;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavRegistry;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Supplies the application shell (menubar data) to every page so module
 * controllers never touch shared navigation state.
 */
@ControllerAdvice
public class ShellModelAdvice {

    private final NavRegistry nav;

    public ShellModelAdvice(NavRegistry nav) {
        this.nav = nav;
    }

    @ModelAttribute("menus")
    public Object menus() {
        return nav.all();
    }

    @ModelAttribute("fileItems")
    public List<NavItem> fileItems() {
        return HomeController.FILE_ITEMS;
    }
}
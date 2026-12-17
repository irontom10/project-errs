package net.errs.internal.labor;

import java.util.List;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import org.springframework.stereotype.Component;

/** Registers the legacy "Labor" menubar dropdown. */
@Component
public class LaborNavContributor implements NavMenuContributor {

    @Override
    public NavMenu menu() {
        return new NavMenu("Labor", List.of(
                new NavItem("Labor Types", "/labor"),
                new NavItem("Labor Track Types", "/labor/tracks"),
                new NavItem("Labor Prices", "/labor/prices"),
                new NavItem("Employee Rates", "/labor/employees"),
                new NavItem("Employee Commissions",
                        "/labor/commissions")));
    }
}
package net.errs.internal.inventory;

import java.util.List;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import org.springframework.stereotype.Component;

/** Registers the legacy "Inventory" menubar dropdown. */
@Component
public class InventoryNavContributor implements NavMenuContributor {

    @Override
    public NavMenu menu() {
        return new NavMenu("Inventory", List.of(
                new NavItem("View Inventory List", "/inventory"),
                new NavItem("View Low Inventory List", "/inventory/low"),
                new NavItem("Stock Adjustment", "/inventory/adjust"),
                new NavItem("Inventory History", "/inventory/history")));
    }
}
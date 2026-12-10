package net.errs.common.nav;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Collects module navigation without shared-file edits. */
@Component
public class NavRegistry {

    private final Map<String, NavMenu> byLabel = new LinkedHashMap<>();

    public NavRegistry(List<NavMenuContributor> contributors) {
        for (NavMenuContributor c : contributors) {
            NavMenu menu = c.menu();
            byLabel.put(menu.label(), menu);
        }
    }

    /** Items for a legacy menubar label, empty when no module owns it. */
    public List<NavItem> itemsFor(String label) {
        NavMenu menu = byLabel.get(label);
        return menu == null ? List.of() : menu.items();
    }

    public Map<String, NavMenu> all() {
        return Map.copyOf(byLabel);
    }
}
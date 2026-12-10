package net.errs.common.nav;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Collects module navigation without shared-file edits. Multiple
 *  contributors may share a legacy label; items are merged in
 *  registration order. */
@Component
public class NavRegistry {

    private final Map<String, NavMenu> byLabel = new LinkedHashMap<>();

    public NavRegistry(List<NavMenuContributor> contributors) {
        for (NavMenuContributor c : contributors) {
            NavMenu menu = c.menu();
            NavMenu existing = byLabel.get(menu.label());
            if (existing == null) {
                byLabel.put(menu.label(), menu);
            } else {
                List<NavItem> merged = new ArrayList<>(existing.items());
                merged.addAll(menu.items());
                byLabel.put(menu.label(),
                        new NavMenu(menu.label(), merged));
            }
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
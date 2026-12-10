package net.errs.common.nav;

import java.util.List;

/**
 * A menubar menu owned by a module. The menubar LABELS are the fixed
 * legacy set (File, Work Orders/Estimates, ...); a contributor supplies
 * the dropdown items for the menu whose label matches, so modules never
 * edit shared navigation files.
 */
public record NavMenu(String label, List<NavItem> items) {

    /** Legacy menubar labels, in legacy order. */
    public static final List<String> LEGACY_LABELS = List.of(
            "File", "Work Orders/Estimates", "Canned Jobs", "Employees",
            "Customers", "Accounting Detail", "Parts", "Inventory",
            "Vendors", "Labor", "Reports/Marketing", "System");
}
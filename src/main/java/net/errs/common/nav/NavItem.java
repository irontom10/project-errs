package net.errs.common.nav;

import java.util.List;

/** One clickable entry in a menubar dropdown or the main menu. */
public record NavItem(String label, String href) {
}
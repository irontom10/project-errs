package net.errs.internal.parts;

import java.util.List;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import org.springframework.stereotype.Component;

/** Registers the legacy "Parts" menubar dropdown. */
@Component
public class PartsNavContributor implements NavMenuContributor {

    @Override
    public NavMenu menu() {
        return new NavMenu("Parts", List.of(
                new NavItem("Part Search", "/parts"),
                new NavItem("Tire Search", "/parts?tires=on"),
                new NavItem("Add Part", "/parts/new"),
                new NavItem("Part Categories", "/parts/categories"),
                new NavItem("Parts Groups", "/parts/groups"),
                new NavItem("Parts Price Update", "/parts/price-update"),
                new NavItem("Parts Usage", "/parts/usage")));
    }
}
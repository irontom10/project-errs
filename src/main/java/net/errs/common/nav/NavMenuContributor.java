package net.errs.common.nav;

/** Implemented by each module to register its menubar dropdown. */
public interface NavMenuContributor {

    NavMenu menu();
}
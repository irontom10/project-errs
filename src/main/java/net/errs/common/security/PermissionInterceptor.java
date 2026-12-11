package net.errs.common.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces per-user module permissions (legacy tblSec parity) on
 * authenticated requests. Anonymous requests pass through — the security
 * filter chain handles authentication; this interceptor only gates
 * authorization for logged-in accounts.
 *
 * <p>A user with no rows in shop_user_permissions may access every
 * module (legacy Owner semantics); any row restricts the user to the
 * modules with allowed=1. Baseline routes are never gated.</p>
 */
@Component
public class PermissionInterceptor implements HandlerInterceptor {

    private final UserPermissions permissions;

    public PermissionInterceptor(UserPermissions permissions) {
        this.permissions = permissions;
    }

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) throws Exception {
        Authentication auth =
                SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof AuthUser user)) {
            return true;
        }
        String module = UserPermissions.moduleOf(request.getRequestURI());
        if (module.isEmpty()) {
            return true;
        }
        if (!permissions.allows(user.userId(), module)) {
            response.sendError(403, "not permitted for this account");
            return false;
        }
        return true;
    }
}
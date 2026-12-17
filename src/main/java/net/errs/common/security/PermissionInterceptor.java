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
        if (!permissions.active(user.userId())) {
            if (request.getSession(false) != null) request.getSession(false).invalidate();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            response.sendError(403, "account inactive");
            return false;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // User administration and shop-wide document numbering are
        // owner-only even when System read access is granted.
        if ((path.startsWith("/system/users") || path.startsWith("/api/v1/system/users")
                || path.startsWith("/system/groups")
                || path.startsWith("/system/starting-numbers"))
                && permissions.allowedModules(user.userId()) != null) {
            response.sendError(403, "owner access required");
            return false;
        }
        String module = UserPermissions.moduleOf(path);
        if (module.isEmpty()) {
            return true;
        }
        var allowed = permissions.allowedModules(user.userId());
        String action = UserPermissions.actionPermission(module, request.getMethod(), path);
        if (allowed != null && (!allowed.contains(module) || (!action.isEmpty() && !allowed.contains(action)))) {
            response.sendError(403, "not permitted for this account");
            return false;
        }
        if (!java.util.List.of("GET","HEAD","OPTIONS").contains(request.getMethod())) {
            net.errs.engine.EngineAudit.bind(new net.errs.engine.EngineAudit.Actor(user.shopId(),user.userId(),request.getMethod(),path));
        }
        return true;
    }

    @Override public void afterCompletion(HttpServletRequest request,HttpServletResponse response,Object handler,Exception e) {
        net.errs.engine.EngineAudit.clear();
    }
}
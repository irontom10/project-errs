package net.errs.common.security;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import net.errs.common.nav.NavRegistry;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Component;

/**
 * Per-user module permissions (legacy tblSec parity, module granularity).
 *
 * <p>Semantics: a user with no rows in shop_user_permissions may access
 * every module (legacy "Owner" semantics); the presence of rows restricts
 * the user to the modules with allowed=1. Baseline routes (home, login,
 * setup, logout, about, error, static) are always allowed and are never
 * stored here.</p>
 *
 * <p>Legacy parity: tblSec stored one Access boolean per user × menu
 * head × menu item (117 rows per user in the historical MDB). ERRS
 * reproduces the allow/deny model at MODULE granularity (first route
 * segment) — the legacy head/item subdivision has no ERRS counterpart
 * because ERRS menus are flat nav lists. Documented in DEPLOYMENT.md §4.</p>
 */
@Component
public class UserPermissions {

    private final DataSource ds;
    private final net.errs.common.web.ShopContext shop;
    /** Lazy: NavRegistry collects SystemPageController (a contributor),
     *  which needs UserPermissions — direct injection would cycle. */
    private final org.springframework.beans.factory.ObjectProvider<NavRegistry> nav;

    public UserPermissions(DataSource ds,
                           org.springframework.beans.factory.ObjectProvider<NavRegistry> nav,
                           net.errs.common.web.ShopContext shop) {
        this.ds = ds;
        this.nav = nav;
        this.shop = shop;
    }

    /** All gateable module keys, derived from the live nav registry
     *  (first path segment of every nav item href, baseline excluded). */
    public List<String> modules() {
        Set<String> keys = new TreeSet<>();
        for (var menu : nav.getObject().all().values()) {
            for (var item : menu.items()) {
                String key = moduleOf(item.href());
                if (!key.isEmpty()) {
                    keys.add(key);
                }
            }
        }
        return List.copyOf(keys);
    }

    /** Allowed module keys for the user; null = unrestricted (no rows).
     *  Rows existing with none allowed = deny-all (empty set). */
    public Set<String> allowedModules(long userId) {
        try (Connection conn = ds.getConnection()) {
            var rows = EngineDb.queryList(conn,
                    "SELECT u.is_owner, p.module_key, p.allowed FROM shop_users u"
                    + " LEFT JOIN shop_user_permissions p ON p.user_id = u.user_id"
                    + " WHERE u.user_id = ? AND u.shop_id = ? AND u.active = TRUE",
                    rs -> new PermissionRow(rs.getBoolean(1), rs.getString(2), rs.getBoolean(3)),
                    userId, shop.shopId());
            if (!rows.isEmpty() && rows.getFirst().owner()) return null;
            Set<String> keys = new HashSet<>();
            for (PermissionRow row : rows) {
                if (row.allowed() && row.module() != null) keys.add(row.module());
            }
            return keys;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("permission lookup failed", e);
        }
    }

    private record PermissionRow(boolean owner, String module, boolean allowed) {}

    public boolean allows(long userId, String module) {
        Set<String> allowed = allowedModules(userId);
        return allowed == null || allowed.contains(module);
    }

    public boolean active(long userId) {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.querySingle(conn,
                    "SELECT user_id FROM shop_users WHERE user_id = ? AND shop_id = ? AND active = TRUE",
                    rs -> rs.getLong(1), userId, shop.shopId()) != null;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("account lookup failed", e);
        }
    }

    public void clearPermissions(long userId) {
        replacePermissions(userId, true, List.of(), List.of());
    }

    public void setPermissions(long userId, List<String> allModules, List<String> allowed) {
        if (!allModules.containsAll(allowed)) throw new ErrsException.Validation("unknown permission");
        replacePermissions(userId, false, allModules, allowed);
    }

    private void replacePermissions(long userId, boolean owner, List<String> allModules, List<String> allowed) {
        new EngineDb(ds).inTx(conn -> {
            if (EngineDb.querySingle(conn,
                    "SELECT user_id FROM shop_users WHERE user_id = ? AND shop_id = ? FOR UPDATE",
                    rs -> rs.getLong(1), userId, shop.shopId()) == null) {
                throw new ErrsException.NotFound("account not found");
            }
            EngineDb.exec(conn, "UPDATE shop_users SET is_owner = ? WHERE user_id = ? AND shop_id = ?",
                    owner, userId, shop.shopId());
            EngineDb.exec(conn, "DELETE FROM shop_user_permissions WHERE user_id = ?", userId);
            for (String key : allModules) {
                EngineDb.exec(conn, "INSERT INTO shop_user_permissions (user_id,module_key,allowed) VALUES (?,?,?)",
                        userId, key, allowed.contains(key));
            }
            return null;
        });
    }

    /**
     * Module key for a request path: first segment after "/", or the
     * segment after /api/v1/. "" for baseline routes (never restricted).
     */
    public static String moduleOf(String path) {
        if (path == null || path.isEmpty() || path.equals("/")) return "";
        String p = path.startsWith("/") ? path.substring(1) : path;
        if (p.startsWith("api/v1/")) p = p.substring("api/v1/".length());
        int slash = p.indexOf('/');
        String head = slash < 0 ? p : p.substring(0, slash);
        return BASELINE.contains(head) ? "" : head;
    }

    /** Routes that are always reachable (never permission-gated). */
    private static final Set<String> BASELINE = Set.of(
            "", "login", "setup", "logout", "about", "error",
            "css", "scripts", "icons", "fonts", "favicon.ico");
}
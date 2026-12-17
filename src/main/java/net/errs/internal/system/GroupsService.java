package net.errs.internal.system;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import net.errs.common.security.UserPermissions;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Legacy frmAddGroups / frmSecSettings parity (round-8 lane):
 *
 * <ul>
 *   <li>frmAddGroups (corpus 77542-77568): "You must first enter a
 *       Group ID before you can continue.", the new-group prompt
 *       ("Do you want to add X as a new group? X is not in the
 *       database") and the Save/Cancel contract.</li>
 *   <li>frmSecSettings/Sub (corpus 28770-28960, 79590-79680): the
 *       per-user security grid — pick a user (tblSecUsers), set the
 *       ItemText/Access Yes-No rows (qrySecEditItems), add/edit/
 *       delete users, change passwords.</li>
 * </ul>
 *
 * <p>ERRS extends shop_users + shop_user_permissions with
 * {@code user_groups} / {@code user_group_members} /
 * {@code user_group_permissions} (migration 0020): a group collects
 * module keys that its members inherit. Enforcement stays in
 * UserPermissions.allowedModules (owner override, deny-by-default);
 * group rows are unioned there. The per-item (action) keys are the
 * existing module.edit/delete/close/reverse grants — the users page
 * already renders them, no cosmetic-only checkboxes.</p>
 */
@Service
public class GroupsService {

    /** One group row with members + allowed keys. */
    public record Group(long groupId, String name, List<Member> members,
                        Set<String> allowed) {
    }

    public record Member(long userId, String username) {
    }

    private final DataSource ds;
    private final ShopContext shop;
    private final UserPermissions permissions;

    public GroupsService(DataSource ds, ShopContext shop,
                         UserPermissions permissions) {
        this.ds = ds;
        this.shop = shop;
        this.permissions = permissions;
    }

    // ------------------------------------------------------------------
    // reads
    // ------------------------------------------------------------------

    public List<Group> listGroups() {
        try (Connection conn = ds.getConnection()) {
            var groups = EngineDb.queryList(conn,
                    "SELECT group_id, group_name FROM user_groups"
                    + " WHERE shop_id = ? ORDER BY group_name",
                    rs -> {
                        Map2 m = new Map2(rs.getLong(1), rs.getString(2));
                        return m;
                    }, shop.shopId());
            List<Group> out = new ArrayList<>();
            for (Map2 g : groups) {
                out.add(new Group(g.id, g.name, members(conn, g.id),
                        allowedKeys(conn, g.id)));
            }
            return out;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("group list failed", e);
        }
    }

    /** Shop accounts for the member picker (legacy cboUser:
     *  SELECT DISTINCTROW tblSecUsers.SecUser FROM tblSecUsers). */
    public List<Member> shopUsers() {
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT user_id, username FROM shop_users"
                    + " WHERE shop_id = ? ORDER BY username",
                    rs -> new Member(rs.getLong(1), rs.getString(2)),
                    shop.shopId());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("user list failed", e);
        }
    }

    /** The allowed module keys a user inherits from its groups. */
    public Set<String> groupKeys(long userId) {
        try (Connection conn = ds.getConnection()) {
            return groupKeys(conn, userId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("group keys failed", e);
        }
    }

    // ------------------------------------------------------------------
    // frmAddGroups contract
    // ------------------------------------------------------------------

    public long createGroup(String name) {
        String clean = requireName(name);
        try (Connection conn = ds.getConnection()) {
            String dupe = EngineDb.querySingle(conn,
                    "SELECT group_name FROM user_groups WHERE shop_id = ?"
                    + " AND LOWER(group_name) = ?",
                    rs -> rs.getString(1), shop.shopId(),
                    clean.toLowerCase(Locale.ROOT));
            if (dupe != null) {
                throw new ErrsException.Validation(
                        "The group name \"" + dupe + "\" is already"
                        + " in use.");
            }
            long id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO user_groups (shop_id, group_name)"
                    + " VALUES (?, ?)", shop.shopId(), clean);
            EngineAudit.detail(conn, "GROUP_CREATE",
                    "shop/" + shop.shopId(), "name=" + clean,
                    "group=" + id);
            return id;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("group create failed", e);
        }
    }

    public void renameGroup(long groupId, String name) {
        String clean = requireName(name);
        try (Connection conn = ds.getConnection()) {
            requireGroup(conn, groupId);
            String dupe = EngineDb.querySingle(conn,
                    "SELECT group_name FROM user_groups WHERE shop_id = ?"
                    + " AND LOWER(group_name) = ? AND group_id <> ?",
                    rs -> rs.getString(1), shop.shopId(),
                    clean.toLowerCase(Locale.ROOT), groupId);
            if (dupe != null) {
                throw new ErrsException.Validation(
                        "The group name \"" + dupe + "\" is already"
                        + " in use.");
            }
            String before = EngineDb.querySingle(conn,
                    "SELECT group_name FROM user_groups WHERE group_id = ?",
                    rs -> rs.getString(1), groupId);
            EngineDb.exec(conn, "UPDATE user_groups SET group_name = ?"
                    + " WHERE shop_id = ? AND group_id = ?",
                    clean, shop.shopId(), groupId);
            EngineAudit.detail(conn, "GROUP_RENAME",
                    "group/" + groupId, "name=" + before, "name=" + clean);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("group rename failed", e);
        }
    }

    /** Delete group + members + permission rows (legacy delete
     *  confirmation: "Are you sure that you want to ..."). */
    public void deleteGroup(long groupId) {
        try (Connection conn = ds.getConnection()) {
            new EngineDb(ds).inTx(c -> {
                var row = EngineDb.queryRow(c,
                        "SELECT group_name FROM user_groups WHERE shop_id"
                        + " = ? AND group_id = ?", shop.shopId(), groupId);
                if (row == null) {
                    throw new ErrsException.NotFound(
                            "Group not found: " + groupId);
                }
                EngineDb.exec(c, "DELETE FROM user_group_members"
                        + " WHERE group_id = ?", groupId);
                EngineDb.exec(c, "DELETE FROM user_group_permissions"
                        + " WHERE group_id = ?", groupId);
                EngineDb.exec(c, "DELETE FROM user_groups WHERE shop_id = ?"
                        + " AND group_id = ?", shop.shopId(), groupId);
                EngineAudit.detail(c, "GROUP_DELETE",
                        "group/" + groupId, "name=" + row.get("group_name"),
                        "deleted");
                return null;
            });
        } catch (SQLException e) {
            throw new ErrsException.Invariant("group delete failed", e);
        }
    }

    // ------------------------------------------------------------------
    // members
    // ------------------------------------------------------------------

    public void addMember(long groupId, long userId) {
        try (Connection conn = ds.getConnection()) {
            requireGroup(conn, groupId);
            if (EngineDb.querySingle(conn,
                    "SELECT user_id FROM shop_users WHERE shop_id = ?"
                    + " AND user_id = ?", rs -> rs.getLong(1),
                    shop.shopId(), userId) == null) {
                throw new ErrsException.Validation(
                        "That user is not in this shop.");
            }
            Long existing = EngineDb.querySingle(conn,
                    "SELECT group_id FROM user_group_members"
                    + " WHERE group_id = ? AND user_id = ?",
                    rs -> rs.getLong(1), groupId, userId);
            if (existing != null) {
                throw new ErrsException.Validation(
                        "That user is already a member.");
            }
            EngineDb.exec(conn, "INSERT INTO user_group_members"
                    + " (group_id, user_id) VALUES (?, ?)", groupId, userId);
            EngineAudit.detail(conn, "GROUP_MEMBER_ADD",
                    "group/" + groupId, "user=" + userId, "added");
        } catch (SQLException e) {
            throw new ErrsException.Invariant("member add failed", e);
        }
    }

    public void removeMember(long groupId, long userId) {
        try (Connection conn = ds.getConnection()) {
            requireGroup(conn, groupId);
            Long existing = EngineDb.querySingle(conn,
                    "SELECT group_id FROM user_group_members"
                    + " WHERE group_id = ? AND user_id = ?",
                    rs -> rs.getLong(1), groupId, userId);
            if (existing == null) {
                throw new ErrsException.NotFound(
                        "Membership not found: " + groupId + "/" + userId);
            }
            EngineDb.exec(conn, "DELETE FROM user_group_members"
                    + " WHERE group_id = ? AND user_id = ?",
                    groupId, userId);
            EngineAudit.detail(conn, "GROUP_MEMBER_REMOVE",
                    "group/" + groupId, "user=" + userId, "removed");
        } catch (SQLException e) {
            throw new ErrsException.Invariant("member remove failed", e);
        }
    }

    // ------------------------------------------------------------------
    // permissions (legacy ItemText/Access Yes-No rows)
    // ------------------------------------------------------------------

    public void setGroupPermissions(long groupId, List<String> allModules,
                                    List<String> allowed) {
        if (!allModules.containsAll(allowed)) {
            throw new ErrsException.Validation("unknown permission");
        }
        try (Connection conn = ds.getConnection()) {
            requireGroup(conn, groupId);
            Set<String> previous = allowedKeys(conn, groupId);
            new EngineDb(ds).inTx(c -> {
                EngineDb.exec(c, "DELETE FROM user_group_permissions"
                        + " WHERE group_id = ?", groupId);
                for (String key : allowed) {
                    EngineDb.exec(c, "INSERT INTO user_group_permissions"
                            + " (group_id, module_key, allowed)"
                            + " VALUES (?, ?, 1)", groupId, key);
                }
                EngineAudit.detail(c, "GROUP_PERMISSIONS",
                        "group/" + groupId, "allowed=" + new TreeSet<>(previous),
                        "allowed=" + new TreeSet<>(allowed));
                return null;
            });
        } catch (SQLException e) {
            throw new ErrsException.Invariant("group permissions failed", e);
        }
    }

    /** Keys the permission page renders (legacy knownKeys parity). */
    public List<String> knownKeys() {
        return permissions.modules();
    }

    // ------------------------------------------------------------------
    // internals
    // ------------------------------------------------------------------

    private static String requireName(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) {
            // legacy frmAddGroups.cmdClose_Click guard message
            throw new ErrsException.Validation(
                    "You must first enter a Group ID before you can"
                    + " continue.");
        }
        if (clean.length() > 80) {
            throw new ErrsException.Validation("Group name is too long");
        }
        return clean;
    }

    private void requireGroup(Connection conn, long groupId)
            throws SQLException {
        if (EngineDb.querySingle(conn,
                "SELECT group_id FROM user_groups WHERE shop_id = ?"
                + " AND group_id = ?", rs -> rs.getLong(1),
                shop.shopId(), groupId) == null) {
            throw new ErrsException.NotFound("Group not found: " + groupId);
        }
    }

    private List<Member> members(Connection conn, long groupId)
            throws SQLException {
        return EngineDb.queryList(conn,
                "SELECT m.user_id, u.username FROM user_group_members m"
                + " JOIN shop_users u ON u.user_id = m.user_id"
                + " WHERE m.group_id = ? ORDER BY u.username",
                rs -> new Member(rs.getLong(1), rs.getString(2)), groupId);
    }

    private Set<String> allowedKeys(Connection conn, long groupId)
            throws SQLException {
        return new LinkedHashSet<>(EngineDb.queryList(conn,
                "SELECT module_key FROM user_group_permissions"
                + " WHERE group_id = ? AND allowed = 1",
                rs -> rs.getString(1), groupId));
    }

    public static Set<String> groupKeys(Connection conn, long userId)
            throws SQLException {
        return new LinkedHashSet<>(EngineDb.queryList(conn,
                "SELECT p.module_key FROM user_group_members m"
                + " JOIN user_group_permissions p"
                + " ON p.group_id = m.group_id AND p.allowed = 1"
                + " JOIN user_groups g ON g.group_id = m.group_id"
                + " JOIN shop_users u ON u.user_id = m.user_id"
                + " WHERE u.shop_id = g.shop_id AND u.user_id = ?"
                + " AND u.active = TRUE",
                rs -> rs.getString(1), userId));
    }

    /** Internal tuple (avoids a record import clash in the lambda). */
    private record Map2(long id, String name) {
    }
}

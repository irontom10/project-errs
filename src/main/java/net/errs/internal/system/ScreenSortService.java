package net.errs.internal.system;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * frmScreenSorts parity (round-8 lane): per-user grid sort
 * preferences (legacy tblMCISortFields FormNumber/FieldName/
 * DisplayName, corpus 2213/28736; kb/15 row 357 placed the form
 * under System -> System Utilities). ERRS persists the choice per
 * user and grid on the migration-0020 screen_sorts table; a saved
 * preference is the grid's default sort until the user clicks a
 * column header again (an explicit click wins and is persisted).
 *
 * <p>The registry covers the system-owned grids; module grids adopt
 * the same service with their own GridSpec (documented adoption
 * path in PARITY-SYSTEM.md).</p>
 */
@Service
public class ScreenSortService {

    /** One registrable grid with its sortable field keys. */
    public record GridSpec(String key, String label,
                           List<String> fields) {}

    /** One saved preference row. */
    public record Pref(String gridKey, String fieldKey,
                       String direction) {}

    private static final List<GridSpec> GRIDS = List.of(
            new GridSpec("users", "User Management",
                    SystemService.userColumns().stream()
                            .map(ListGrid.Column::key).toList()));

    private final DataSource ds;
    private final ShopContext shop;

    public ScreenSortService(DataSource ds, ShopContext shop) {
        this.ds = ds;
        this.shop = shop;
    }

    public List<GridSpec> grids() {
        return GRIDS;
    }

    /** The saved preference for a user+grid (shop-scoped via the
     *  user row); empty when never set or the user left the shop. */
    public Optional<Pref> saved(long userId, String gridKey) {
        try (Connection conn = ds.getConnection()) {
            return Optional.ofNullable(EngineDb.querySingle(conn,
                    "SELECT s.field_key, s.direction FROM screen_sorts s"
                    + " JOIN shop_users u ON u.user_id = s.user_id"
                    + " WHERE s.user_id = ? AND s.shop_id = ?"
                    + " AND s.grid_key = ? AND u.shop_id = ?",
                    rs -> new Pref(gridKey, rs.getString(1),
                            rs.getString(2)),
                    userId, shop.shopId(), gridKey, shop.shopId()));
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "screen sort read failed", e);
        }
    }

    /** Validate + upsert; audited. */
    public void save(long userId, String gridKey, String fieldKey,
                     String direction) {
        GridSpec grid = requireGrid(gridKey);
        if (!grid.fields().contains(fieldKey)) {
            throw new ErrsException.Validation(
                    "Unknown sort field for " + gridKey + ".");
        }
        if (!List.of("asc", "desc").contains(direction)) {
            throw new ErrsException.Validation(
                    "Sort direction must be asc or desc.");
        }
        try (Connection conn = ds.getConnection()) {
            requireUser(conn, userId);
            EngineDb.exec(conn,
                    "INSERT INTO screen_sorts (shop_id, user_id,"
                    + " grid_key, field_key, direction, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?, NOW(6))"
                    + " ON DUPLICATE KEY UPDATE field_key ="
                    + " VALUES(field_key), direction ="
                    + " VALUES(direction), updated_at = NOW(6)",
                    shop.shopId(), userId, gridKey, fieldKey, direction);
            EngineAudit.detail(conn, "SCREEN_SORT",
                    "user/" + userId + "/" + gridKey,
                    "field=" + fieldKey, "field=" + fieldKey);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "screen sort write failed", e);
        }
    }

    /** Drop the saved preference (grid falls back to its default). */
    public void reset(long userId, String gridKey) {
        requireGrid(gridKey);
        try (Connection conn = ds.getConnection()) {
            Long existing = EngineDb.querySingle(conn,
                    "SELECT sort_id FROM screen_sorts WHERE shop_id = ?"
                    + " AND user_id = ? AND grid_key = ?",
                    rs -> rs.getLong(1), shop.shopId(), userId,
                    gridKey);
            if (existing == null) {
                throw new ErrsException.NotFound(
                        "No saved sort for " + gridKey + ".");
            }
            EngineDb.exec(conn,
                    "DELETE FROM screen_sorts WHERE shop_id = ?"
                    + " AND user_id = ? AND grid_key = ?",
                    shop.shopId(), userId, gridKey);
            EngineAudit.detail(conn, "SCREEN_SORT",
                    "user/" + userId + "/" + gridKey,
                    "saved", "reset");
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "screen sort reset failed", e);
        }
    }

    /** All saved preferences of one user (page listing). */
    public List<Pref> all(long userId) {
        try (Connection conn = ds.getConnection()) {
            List<Pref> out = new ArrayList<>();
            EngineDb.queryList(conn,
                    "SELECT s.grid_key, s.field_key, s.direction"
                    + " FROM screen_sorts s WHERE s.shop_id = ? AND"
                    + " s.user_id = ? ORDER BY s.grid_key",
                    rs -> {
                        out.add(new Pref(rs.getString(1),
                                rs.getString(2), rs.getString(3)));
                        return 0;
                    },
                    shop.shopId(), userId);
            return out;
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "screen sort list failed", e);
        }
    }

    private static GridSpec requireGrid(String gridKey) {
        return GRIDS.stream().filter(g -> g.key().equals(gridKey))
                .findFirst()
                .orElseThrow(() -> new ErrsException.Validation(
                        "Unknown grid: " + gridKey));
    }

    private void requireUser(Connection conn, long userId)
            throws SQLException {
        // callers pass the authenticated user; prove shop membership
        // so a foreign id cannot plant rows here
        if (EngineDb.querySingle(conn,
                "SELECT user_id FROM shop_users WHERE user_id = ?"
                + " AND shop_id = ? AND active = TRUE",
                rs -> rs.getLong(1), userId, shop.shopId()) == null) {
            throw new ErrsException.Validation(
                    "That user is not in this shop.");
        }
    }
}

package net.errs.internal.system;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * frmPrevRec parity (round-8 lane): record-to-record navigation for
 * detail pages that lack it (legacy ORPHAN form, kb/15 row 325:
 * replaced by explicit detail links — kb/13 delta 6 family). ERRS
 * exposes Previous/Next links by primary-key order within the same
 * shop; global (imported) record families nav across the whole set,
 * mirroring the legacy single-file layout.
 *
 * <p>Table/column fragments come from a fixed whitelist — ids are
 * the only bound parameters, so no caller input reaches SQL.</p>
 */
@Service
public class RecordNavService {

    /** Neighbours of one record by primary-key order. */
    public record Nav(Long prevId, Long nextId) {}

    private record Spec(String table, String column,
                        boolean shopScoped, String extra) {}

    private static final Map<String, Spec> SPECS = Map.of(
            "workorders", new Spec("work_orders", "work_order_id",
                    true, null),
            "estimates", new Spec("estimates", "estimate_id",
                    true, null),
            "customers", new Spec("customers", "customer_id",
                    false, null),
            "vehicles", new Spec("assets", "asset_id",
                    false, "asset_kind = 'vehicle' AND deleted_at IS NULL"));

    private final DataSource ds;
    private final ShopContext shop;

    public RecordNavService(DataSource ds, ShopContext shop) {
        this.ds = ds;
        this.shop = shop;
    }

    public Nav nav(String entity, long id) {
        Spec spec = SPECS.get(entity);
        if (spec == null) {
            throw new ErrsException.Validation("Unknown record family");
        }
        try (Connection conn = ds.getConnection()) {
            return new Nav(
                    neighbour(conn, spec, id, true),
                    neighbour(conn, spec, id, false));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("record nav failed", e);
        }
    }

    private Long neighbour(Connection conn, Spec spec, long id,
                           boolean previous) throws SQLException {
        String sql = "SELECT " + spec.column() + " FROM " + spec.table()
                + " WHERE "
                + (spec.shopScoped() ? "shop_id = ? AND " : "")
                + (spec.extra() != null ? spec.extra() + " AND " : "")
                + spec.column() + (previous ? " < ?" : " > ?")
                + " ORDER BY " + spec.column()
                + (previous ? " DESC" : " ASC") + " LIMIT 1";
        Object[] args = spec.shopScoped()
                ? new Object[]{shop.shopId(), id}
                : new Object[]{id};
        Long out = EngineDb.querySingle(conn, sql, rs -> rs.getLong(1),
                args);
        return out;
    }
}

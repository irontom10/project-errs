package net.errs.common.web;

import java.sql.Connection;
import java.sql.SQLException;
import net.errs.engine.EngineDb;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Resolves the shop the running instance serves, plus per-shop engine
 * policy knobs. The dev instance serves ONE shop (the imported
 * historical population); the id is configuration, never hardcoded.
 */
@Component
public class ShopContext {

    private final DataSource dataSource;
    private final long shopId;
    public ShopContext(DataSource dataSource,
                       @Value("${errs.shop-id}") long shopId) {
        this.dataSource = dataSource;
        this.shopId = shopId;
    }

    public long shopId() { return shopId; }

    /** Immutable snapshot; no process-wide stale mutable cache. */
    public record ShopDetails(String name, String phone) {}

    public ShopDetails details() {
        try (Connection c = dataSource.getConnection()) {
            var row = EngineDb.queryRow(c,
                    "SELECT name, phone FROM shops WHERE shop_id = ?", shopId);
            if (row == null) throw new IllegalStateException("configured shop does not exist");
            Object p = row.get("phone");
            return new ShopDetails((String) row.get("name"), p == null ? null : p.toString());
        } catch (SQLException e) {
            throw new IllegalStateException("shop lookup failed", e);
        }
    }

    public String shopName() { return details().name(); }
    public String phone() { return details().phone(); }
}

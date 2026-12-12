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
    private String shopName;
    private String phone;

    public ShopContext(DataSource dataSource,
                       @Value("${errs.shop-id}") long shopId) {
        this.dataSource = dataSource;
        this.shopId = shopId;
    }

    public long shopId() {
        return shopId;
    }

    /** Shop display name, cached after first read. */
    public synchronized String shopName() {
        loadShop();
        return shopName;
    }

    /** Shop phone, cached after first read; null when unset. */
    public synchronized String phone() {
        loadShop();
        return phone;
    }

    /** Refresh display identity after a committed company settings update. */
    public synchronized void invalidate() {
        shopName = null;
        phone = null;
    }

    private void loadShop() {
        if (shopName != null) {
            return;
        }
        try (Connection c = dataSource.getConnection()) {
            var row = EngineDb.queryRow(c,
                    "SELECT name, phone FROM shops WHERE shop_id = ?",
                    shopId);
            if (row == null) {
                throw new IllegalStateException(
                        "errs.shop-id=" + shopId + " does not exist in shops");
            }
            shopName = (String) row.get("name");
            Object p = row.get("phone");
            phone = p == null ? null : p.toString();
        } catch (SQLException e) {
            throw new IllegalStateException("shop lookup failed", e);
        }
    }
}
package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * EngineHolder first-use contract: a shop missing its stock location
 * fails with the configured typed IllegalStateException (never a bare
 * NPE from unboxing a null lookup), and a failed account-map load
 * publishes NOTHING — the retry must fail with the same typed Mapping,
 * not hand back a half-initialized engine (null account map).
 */
class EngineHolderTest {

    private final List<Long> holderShops = new ArrayList<>();

    @AfterEach
    void closeFixtures() {
        // fx-fix-fixture-hygiene: the TEST HOLDER shops + locations.
        for (long s : holderShops) {
            TestEnv.deleteShopFixtures(TestEnv.dataSource(), s);
        }
        holderShops.clear();
    }

    private static EngineHolder holder(long shopId) {
        javax.sql.DataSource ds = TestEnv.dataSource();
        return new EngineHolder(ds, new ShopContext(ds, shopId),
                new StandardEnvironment(), "REJECT", "ON_GROSS");
    }

    @Test
    void shopWithoutStockLocationFailsTyped() {
        long missing = TestEnv.queryLong(TestEnv.dataSource(),
                "SELECT COALESCE(MAX(shop_id), 0) + 1 FROM shops");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> holder(missing).engine());
        assertTrue(e.getMessage().contains("no stock_locations"),
                "typed actionable message, not a bare NPE: "
                        + e.getMessage());
    }

    @Test
    void failedFirstUsePublishesNoHalfInitializedEngine() {
        // Shop WITH a stock location but NO ledger_accounts: the
        // compat-matrix 1.6 fail-closed check must surface Mapping.
        long shop;
        try (Connection c = TestEnv.dataSource().getConnection()) {
            shop = TestEnv.insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES (?, 'USD')", "TEST HOLDER " + System.nanoTime());
            holderShops.add(shop);
            EngineDb.exec(c,
                    "INSERT INTO stock_locations (shop_id, code, description)"
                    + " VALUES (?, ?, ?)", shop, "MAIN-HOLDER", "holder test");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        EngineHolder holder = holder(shop);
        ErrsException.Mapping first = assertThrows(ErrsException.Mapping.class,
                holder::engine);
        // The failed attempt must not have published: the retry re-runs
        // the load and fails with the same typed error (previously the
        // half-initialized engine was cached and handed back silently).
        assertThrows(ErrsException.Mapping.class, holder::engine);
        assertTrue(first.getMessage().length() > 0);
    }
}

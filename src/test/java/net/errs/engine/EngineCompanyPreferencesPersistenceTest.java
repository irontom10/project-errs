package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.errs.common.web.ShopContext;
import net.errs.common.security.UserPermissions;
import net.errs.internal.system.ShopPreferences;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Requires the disposable MariaDB and company-preferences migration 012. */
class EngineCompanyPreferencesPersistenceTest {

    private final List<TestEnv.Env> envs = new ArrayList<>();

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(envs);
        envs.clear();
    }

    @Test
    void preferencesAreShopScopedAndPartialWritesPreserveOtherTabs() {
        var first = TestEnv.newEnv();
        var second = TestEnv.newEnv();
        envs.add(first);
        envs.add(second);
        long a = first.handles().shopId(), b = second.handles().shopId();
        first.engine().db().inTx(conn -> {
            assertTrue(ShopPreferences.read(conn, a, false).installed());
            ShopPreferences.write(conn, a, Map.of("salesTaxRate", "8", "estimatePolicy", "A"));
            ShopPreferences.write(conn, b, Map.of("salesTaxRate", "5"));
            ShopPreferences.write(conn, a, Map.of("laborRateA", "165"));
            return null;
        });
        first.engine().readTx(conn -> {
            assertEquals("8", ShopPreferences.read(conn, a, false).values().get("salesTaxRate"));
            assertEquals("A", ShopPreferences.read(conn, a, false).values().get("estimatePolicy"));
            assertEquals("165", ShopPreferences.read(conn, a, false).values().get("laborRateA"));
            assertEquals("5", ShopPreferences.read(conn, b, false).values().get("salesTaxRate"));
            assertNull(ShopPreferences.read(conn, b, false).values().get("estimatePolicy"));
            return null;
        });
    }

    @Test
    void cannotAlterAnotherShopsPermissions() {
        var first = TestEnv.newEnv();
        var second = TestEnv.newEnv();
        envs.add(first);
        envs.add(second);
        var ds = TestEnv.dataSource();
        long id = second.engine().db().inTx(conn ->
                EngineDb.insertReturnKey(conn,
                        "INSERT INTO shop_users (username, active, shop_id, password_hash)"
                        + " VALUES (?, TRUE, ?, '')",
                        "PERM-" + UUID.randomUUID(), second.handles().shopId()));
        var own = new UserPermissions(ds, null, new ShopContext(ds, second.handles().shopId()));
        own.setPermissions(id, List.of("system", "parts"), List.of("parts"));
        var other = new UserPermissions(ds, null, new ShopContext(ds, first.handles().shopId()));
        assertThrows(ErrsException.NotFound.class, () -> other.clearPermissions(id));
        assertThrows(ErrsException.NotFound.class, () ->
                other.setPermissions(id, List.of("system", "parts"), List.of("system")));
        assertEquals(Set.of("parts"), own.allowedModules(id));
    }
}

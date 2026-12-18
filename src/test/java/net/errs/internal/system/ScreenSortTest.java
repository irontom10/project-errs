package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * frmScreenSorts parity (tblMCISortFields, corpus 2213/28736):
 * per-user, per-grid sort persistence with validation, isolation
 * and audit.
 */
class ScreenSortTest {

    private Env env;
    private final List<Env> extraEnvs = new ArrayList<>();
    private Handles h;
    private ScreenSortService sorts;
    private long userId;
    private long otherUserId;

    @BeforeEach
    void setUp() throws Exception {
        env = TestEnv.newEnv();
        h = env.handles();
        sorts = new ScreenSortService(TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(), h.shopId()));
        EngineAudit.bind(new EngineAudit.Actor(h.shopId(), 1L,
                "POST", "/system/screen-sorts"));
        try (Connection c = TestEnv.dataSource().getConnection()) {
            userId = EngineDb.insertReturnKey(c,
                    "INSERT INTO shop_users (username, password_hash,"
                    + " active, shop_id) VALUES (?,?,TRUE,?)",
                    "sort-a-" + h.shopId(), "x", h.shopId());
            otherUserId = EngineDb.insertReturnKey(c,
                    "INSERT INTO shop_users (username, password_hash,"
                    + " active, shop_id) VALUES (?,?,TRUE,?)",
                    "sort-b-" + h.shopId(), "x", h.shopId());
        }
    }

    private int auditCount(String action) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM errs_audit_events WHERE"
                    + " shop_id = ? AND action = ?",
                    rs -> rs.getLong(1), h.shopId(), action);
            return n == null ? 0 : n.intValue();
        }
    }

    @Test
    void savedRoundTripsAndAudits() throws Exception {
        assertTrue(sorts.saved(userId, "users").isEmpty());
        sorts.save(userId, "users", "username", "desc");
        Optional<ScreenSortService.Pref> pref =
                sorts.saved(userId, "users");
        assertTrue(pref.isPresent());
        assertEquals("users", pref.get().gridKey());
        assertEquals("username", pref.get().fieldKey());
        assertEquals("desc", pref.get().direction());
        assertEquals(1, auditCount("SCREEN_SORT"));
    }

    @Test
    void upsertIsOneRowPerUserGrid() {
        sorts.save(userId, "users", "username", "asc");
        sorts.save(userId, "users", "created", "desc");
        assertEquals("created", sorts.saved(userId, "users").get()
                .fieldKey());
        assertEquals("desc", sorts.saved(userId, "users").get()
                .direction());
        List<ScreenSortService.Pref> all = sorts.all(userId);
        assertEquals(1, all.size(), "one row per user+grid");
    }

    @Test
    void validationGuardsGridFieldAndDirection() {
        assertThrows(ErrsException.Validation.class,
                () -> sorts.save(userId, "nope", "username", "asc"));
        assertThrows(ErrsException.Validation.class,
                () -> sorts.save(userId, "users", "nope", "asc"));
        assertThrows(ErrsException.Validation.class,
                () -> sorts.save(userId, "users", "username", "sideways"));
        // foreign user id cannot plant rows in this shop
        assertThrows(ErrsException.Validation.class,
                () -> sorts.save(987654321L, "users", "username", "asc"));
    }

    @Test
    void preferencesArePerUser() {
        sorts.save(userId, "users", "username", "desc");
        assertTrue(sorts.saved(otherUserId, "users").isEmpty());
        assertEquals(0, sorts.all(otherUserId).size());
        assertEquals(1, sorts.all(userId).size());
    }

    @Test
    void preferencesAreShopScoped() {
        sorts.save(userId, "users", "username", "desc");
        Env other = TestEnv.newEnv();
        extraEnvs.add(other);
        ScreenSortService otherSorts = new ScreenSortService(
                TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(),
                        other.handles().shopId()));
        // the join on shop_users.shop_id hides foreign rows
        assertTrue(otherSorts.saved(userId, "users").isEmpty());
        assertEquals(0, otherSorts.all(userId).size());
        assertEquals("desc", sorts.saved(userId, "users").get()
                .direction());
    }

    @Test
    void resetRemovesAndGuards() {
        sorts.save(userId, "users", "username", "asc");
        sorts.reset(userId, "users");
        assertTrue(sorts.saved(userId, "users").isEmpty());
        assertThrows(ErrsException.NotFound.class,
                () -> sorts.reset(userId, "users"));
        assertThrows(ErrsException.Validation.class,
                () -> sorts.reset(userId, "nope"));
        assertFalse(sorts.all(userId).stream().anyMatch(
                p -> p.gridKey().equals("users")));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
    }
}

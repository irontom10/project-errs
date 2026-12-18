package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.util.List;
import java.util.ArrayList;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * frmPrevRec parity (kb/15 row 325, kb/13 delta 6 family): previous/
 * next record navigation by primary-key order — boundaries, shop
 * scoping for shop-owned families, the global vehicle/customer sets,
 * and the deleted-row filter for assets.
 */
class RecordNavTest {

    private Env env;
    private final List<Env> extraEnvs = new ArrayList<>();
    private final List<Long> navCustomers = new ArrayList<>();
    private final List<Long> navAssets = new ArrayList<>();
    private Handles h;
    private RecordNavService nav;

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        nav = new RecordNavService(TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(), h.shopId()));
    }

    private long plantWo(String number) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection()) {
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number,"
                    + " shop_id, customer_id, status, created_at,"
                    + " updated_at) VALUES (?,?,?,'open',NOW(6),NOW(6))",
                    number, h.shopId(), h.customerId());
        }
    }

    @Test
    void workOrderNavigationHasBoundaries() throws Exception {
        long a = plantWo("NAV-A");
        long b = plantWo("NAV-B");
        long c = plantWo("NAV-C");
        RecordNavService.Nav mid = nav.nav("workorders", b);
        assertEquals(a, mid.prevId());
        assertEquals(c, mid.nextId());
        RecordNavService.Nav first = nav.nav("workorders", a);
        assertNull(first.prevId());
        assertEquals(b, first.nextId());
        RecordNavService.Nav last = nav.nav("workorders", c);
        assertEquals(b, last.prevId());
        assertNull(last.nextId());
    }

    @Test
    void workOrderNavigationIsShopScoped() throws Exception {
        long mine = plantWo("NAV-S1");
        Env other = TestEnv.newEnv();
        extraEnvs.add(other);
        long foreign;
        try (Connection c = TestEnv.dataSource().getConnection()) {
            foreign = EngineDb.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number,"
                    + " shop_id, customer_id, status, created_at,"
                    + " updated_at)"
                    + " VALUES ('NAV-S2',?,?,'open',NOW(6),NOW(6))",
                    other.handles().shopId(), other.handles().customerId());
        }
        // the foreign shop sees only its own row: no neighbours
        RecordNavService otherNav = new RecordNavService(
                TestEnv.dataSource(),
                new ShopContext(TestEnv.dataSource(),
                        other.handles().shopId()));
        RecordNavService.Nav fromOther = otherNav.nav("workorders",
                foreign);
        assertNull(fromOther.prevId());
        assertNull(fromOther.nextId());
        // and this shop never sees the foreign row
        RecordNavService.Nav mineNav = nav.nav("workorders", mine);
        assertNull(mineNav.prevId());
        assertNull(mineNav.nextId());
    }

    @Test
    void customerAndVehicleFamiliesNavGlobally() throws Exception {
        // customers are global (imported) records: nav spans the set
        long c1;
        long c2;
        try (Connection c = TestEnv.dataSource().getConnection()) {
            c1 = EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', 'NAV C1')");
            c2 = EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', 'NAV C2')");
            navCustomers.add(c1);
            navCustomers.add(c2);
        }
        RecordNavService.Nav mid = nav.nav("customers", c1);
        // c1 is not the newest customer (c2 is), so it has a next
        assertEquals(c2, mid.nextId());

        // vehicles = assets filtered by kind + not deleted
        long v1;
        long v2;
        long deleted;
        try (Connection c = TestEnv.dataSource().getConnection()) {
            v1 = EngineDb.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number)"
                    + " VALUES ('vehicle', 'NAV-V1')");
            v2 = EngineDb.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number)"
                    + " VALUES ('vehicle', 'NAV-V2')");
            deleted = EngineDb.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number,"
                    + " deleted_at) VALUES ('vehicle', 'NAV-V3', NOW(6))");
            navAssets.add(v1);
            navAssets.add(v2);
            navAssets.add(deleted);
        }
        RecordNavService.Nav v = nav.nav("vehicles", v1);
        assertEquals(v2, v.nextId());
        // assets are global: an earlier vehicle exists in the shared
        // set, so prev is present (never the deleted row)
        org.junit.jupiter.api.Assertions.assertNotNull(v.prevId());
        RecordNavService.Nav vMid = nav.nav("vehicles", v2);
        assertEquals(v1, vMid.prevId());
        assertNull(vMid.nextId(), "deleted assets are not neighbours");
    }

    @Test
    void unknownFamilyIsRejected() {
        assertThrows(ErrsException.Validation.class,
                () -> nav.nav("nope", 1L));
    }

    @AfterEach
    void closeFixtures() throws Exception {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
        // fx-fix-fixture-hygiene: the NAV customers and vehicles are
        // global planters this class owns (no env covers them).
        TestEnv.deleteCustomerFixtures(TestEnv.dataSource(),
                navCustomers.stream().mapToLong(Long::longValue).toArray());
        navCustomers.clear();
        try (Connection c = TestEnv.dataSource().getConnection()) {
            for (long a : navAssets) {
                EngineDb.exec(c, "DELETE FROM asset_customer_links"
                        + " WHERE asset_id = ?", a);
                EngineDb.exec(c, "DELETE FROM assets WHERE asset_id = ?",
                        a);
            }
            navAssets.clear();
        }
    }
}

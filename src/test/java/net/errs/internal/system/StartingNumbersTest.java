package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.List;
import java.util.ArrayList;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineAudit;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineHolder;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import net.errs.internal.accounting.PaymentTypesService;
import net.errs.internal.workorder.WorkOrderViewService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * frmStartWONumber / tblStartingNumbers parity (kb/03-db-schema-raw.sql
 * :1016, corpus 20809-20860): configured starts, validation, audit,
 * shop isolation, and the never-regress numbering contract
 * (effective next = max(start_value, MAX(data)+1)).
 */
class StartingNumbersTest {

    private Env env;
    private final List<Env> extraEnvs = new ArrayList<>();
    private Handles h;
    private StartingNumbersService numbers;
    private WorkOrderViewService views;

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        var ds = TestEnv.dataSource();
        numbers = new StartingNumbersService(ds,
                new ShopContext(ds, h.shopId()));
        views = new WorkOrderViewService(ds, new EngineHolder(ds,
                new ShopContext(ds, h.shopId()),
                new StandardEnvironment(), "REJECT", "ON_GROSS"),
                new PaymentTypesService(ds, new ShopContext(ds, h.shopId())));
        EngineAudit.bind(new EngineAudit.Actor(h.shopId(), 1L,
                "POST", "/system/starting-numbers"));
    }

    private void plantWo(String number) throws Exception {
        try (Connection c = TestEnv.dataSource().getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO work_orders (work_order_number,"
                    + " shop_id, customer_id, status, created_at,"
                    + " updated_at) VALUES (?,?,?,'open',NOW(6),NOW(6))",
                    number, h.shopId(), h.customerId());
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

    // ---- service contract ---------------------------------------------------

    @Test
    void defaultsValidateAndPersist() throws Exception {
        assertEquals(1L, numbers.start("workorders"));
        numbers.set("workorders", 500L);
        assertEquals(500L, numbers.start("workorders"));
        // idempotent re-save (each save is audited)
        numbers.set("workorders", 500L);
        assertEquals(500L, numbers.start("workorders"));
        assertEquals(2, auditCount("STARTING_NUMBER"));
        assertThrows(ErrsException.Validation.class,
                () -> numbers.set("nope", 1L));
        assertThrows(ErrsException.Validation.class,
                () -> numbers.set("workorders", -1L));
        assertThrows(ErrsException.Validation.class,
                () -> numbers.set("workorders", 10_000_000_000L));
    }

    @Test
    void rowsCoverTheLegacyKinds() {
        var rows = numbers.rows();
        assertEquals(StartingNumbersService.KINDS,
                rows.stream().map(StartingNumbersService.Row::kind)
                        .toList());
        assertTrue(rows.stream().allMatch(
                r -> r.startValue() == 1L));
    }

    @Test
    void startsAreShopScoped() {
        numbers.set("workorders", 77L);
        Env other = TestEnv.newEnv();
        extraEnvs.add(other);
        StartingNumbersService otherNumbers =
                new StartingNumbersService(TestEnv.dataSource(),
                        new ShopContext(TestEnv.dataSource(),
                                other.handles().shopId()));
        assertEquals(1L, otherNumbers.start("workorders"));
        assertEquals(77L, numbers.start("workorders"));
    }

    // ---- never-regress numbering (frmStartWONumber contract) ----------------

    @Test
    void numberingFollowsStartAndNeverRegressesData() throws Exception {
        // fresh shop: start default 1 -> "1"
        assertEquals("1", views.nextWoNumber());
        // configured start wins while above the data maximum
        numbers.set("workorders", 500L);
        assertEquals("500", views.nextWoNumber());
        // imported/higher identifiers survive: data max wins
        plantWo("900");
        assertEquals("901", views.nextWoNumber());
        numbers.set("workorders", 2L);
        assertEquals("901", views.nextWoNumber());
        // start at/below the data maximum still yields max+1
        numbers.set("workorders", 900L);
        assertEquals("901", views.nextWoNumber());
    }

    @Test
    void counterSaleNumberingUsesItsOwnKind() throws Exception {
        numbers.set("ocsales", 40L);
        assertEquals("OC40", views.nextCounterNumber());
        plantWo("OC39");
        assertEquals("OC40", views.nextCounterNumber());
        plantWo("OC41");
        assertEquals("OC42", views.nextCounterNumber());
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
        TestEnv.closeAll(extraEnvs);
        extraEnvs.clear();
    }
}

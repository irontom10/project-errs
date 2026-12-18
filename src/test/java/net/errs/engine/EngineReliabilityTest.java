package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import net.errs.engine.ar.ArService.Allocation;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Phase 4 reliability: interrupted/concurrent operations must never
 * produce partial commits or silent divergence — exactly one writer wins
 * on duplicate submissions, configuration failures surface at load (no
 * silent account fallback), and concurrent reclose posts once.
 */
class EngineReliabilityTest {

    private Env env;
    private Handles h;
    private ErrsEngine engine;

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        engine = env.engine();
        engine.accounts();
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    private Completion openWo(String num) {
        long wo = engine.workOrders().createWo(num, h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("100"), false, null,
                null, false);
        return engine.workOrders().complete(wo, true, "CREDIT", "13");
    }

    // ---- concurrent duplicate payment submission -------------------------

    @Test
    void concurrentDuplicatePaymentPostsExactlyOnce() throws Exception {
        Completion comp = openWo("WO-REL1");
        int threads = 4;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> failures =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Boolean> successes =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    engine.ar().postPayment(h.customerId(), d("100.00"),
                            "CHECK", LocalDateTime.now(), "RCT-REL1",
                            List.of(new Allocation(comp.invoiceId(),
                                    d("100.00"))));
                    synchronized (successes) { successes.add(true); }
                } catch (Throwable e) {
                    synchronized (failures) { failures.add(e); }
                } finally {
                    done.countDown();
                }
            });
            t.start();
        }
        start.countDown();
        assertTrue(done.await(60, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1, successes.size(),
                "exactly one submission may succeed, got " + successes.size()
                + " failures: " + failures);
        long dupCount = failures.stream()
                .filter(e -> e instanceof ErrsException.Duplicate).count();
        assertEquals(threads - 1, dupCount,
                "all losers must be Duplicate: " + failures);
        // no partial state: one payment row, one journal entry
        engine.runTx(c -> {
            Long pays = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM customer_payments"
                    + " WHERE shop_id = ? AND reference = 'RCT-REL1'",
                    rs -> rs.getLong(1), h.shopId());
            assertEquals(1, pays);
            Long entries = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE shop_id = ?"
                    + " AND source_reference = 'PAYMENT-RCT-REL1'",
                    rs -> rs.getLong(1), h.shopId());
            assertEquals(1, entries);
            Long allocs = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM customer_payment_allocations"
                    + " WHERE customer_payment_id IN (SELECT"
                    + " customer_payment_id FROM customer_payments"
                    + " WHERE shop_id = ? AND reference = 'RCT-REL1')",
                    rs -> rs.getLong(1), h.shopId());
            assertEquals(1, allocs);
        });
    }

    // ---- configuration failures surface at load, never fallback ----------

    @Test
    void unconfiguredSlotFailsClosedAtPointOfUse() {
        // slot absent from config: load succeeds, accountFor refuses —
        // no silent fallback to any account (compat-matrix 1.6)
        var slots = TestEnv.standardSlots();
        slots.remove(AccountMap.INVENTORY_ASSET);
        ErrsEngine engine2 = new ErrsEngine(TestEnv.dataSource(),
                new ErrsEngine.Config(h.shopId(), slots, h.locationId(),
                        net.errs.engine.inventory.InventoryService
                                .NegativePolicy.ALLOW,
                        net.errs.engine.workorder.WoCalculator.TaxPolicy
                                .ON_GROSS));
        AccountMap map = engine2.accounts();
        assertThrows(ErrsException.Mapping.class,
                () -> map.accountFor(AccountMap.INVENTORY_ASSET));
    }

    @Test
    void slotPointingAtMissingAccountFailsClosedAtLoad() {
        // slot configured but account code missing/inactive: load refuses
        var slots = TestEnv.standardSlots();
        slots.put(AccountMap.INVENTORY_ASSET, "9999");
        ErrsEngine engine2 = new ErrsEngine(TestEnv.dataSource(),
                new ErrsEngine.Config(h.shopId(), slots, h.locationId(),
                        net.errs.engine.inventory.InventoryService
                                .NegativePolicy.ALLOW,
                        net.errs.engine.workorder.WoCalculator.TaxPolicy
                                .ON_GROSS));
        assertThrows(ErrsException.Mapping.class, engine2::accounts);
    }

    // ---- concurrent reclose posts once ------------------------------------

    @Test
    void concurrentReclosePostsOnce() throws Exception {
        long wo = engine.workOrders().createWo("WO-REL2", h.customerId(),
                null, null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("100"), false, null,
                null, false);
        engine.workOrders().complete(wo, false, "CASH", "C");
        engine.workOrders().reopen(wo, "reopened for test");
        int threads = 3;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Throwable> failures =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Boolean> successes =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    engine.workOrders().reclose(wo, true, "CREDIT", "13", 2);
                    synchronized (successes) { successes.add(true); }
                } catch (Throwable e) {
                    synchronized (failures) { failures.add(e); }
                } finally {
                    done.countDown();
                }
            });
            t.start();
        }
        start.countDown();
        assertTrue(done.await(60, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1, successes.size(),
                "exactly one reclose may succeed: " + failures);
        assertEquals(threads - 1,
                failures.stream()
                        .filter(e -> e instanceof ErrsException.Duplicate)
                        .count(),
                "losers must be Duplicate: " + failures);
        engine.runTx(c -> {
            Long entries = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM journal_entries"
                    + " WHERE shop_id = ?"
                    + " AND source_reference = 'WO-REL2:close2'",
                    rs -> rs.getLong(1), h.shopId());
            assertEquals(1, entries);
        });
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}
package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import net.errs.engine.ar.ArService.Allocation;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** F4 width-cap sweep for the billing write paths (queue
 *  fx-edge-sweep-billing): AR payment method is VARCHAR(30) in both
 *  schemas (portable-v1.sql + errs_db_2) and every caller
 *  (AccountingApiController/AccountingPageController,
 *  WorkOrderPageController frmPayments) passes it through uncapped —
 *  an over-width method hit MySQL 1406 as Invariant 500 where
 *  Validation 400 is owed. AP already caps method at the module edge
 *  (ApModuleService.pay, 30); AR had no cap anywhere. */
class EngineBillingEdgeSweepTest {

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

    @Test
    void arOverlongPaymentMethodIsValidation() {
        // 31 chars into VARCHAR(30): RED — surfaced as Invariant 500
        // ("payment insert failed", MySQL 1406 Data too long) before
        // the entry cap landed.
        Completion comp = openWo("WO-BILLM1");
        String ref = "BILLM1-" + System.nanoTime();
        assertThrows(ErrsException.Validation.class, () ->
                engine.ar().postPayment(h.customerId(), d("100.00"),
                        "M".repeat(31), LocalDateTime.now(), ref,
                        List.of(new Allocation(comp.invoiceId(),
                                d("100.00")))));
        // Rollback: the rejected payment leaves no trace.
        assertEquals(0, TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM customer_payments WHERE reference = ?",
                ref));
    }

    @Test
    void arPaymentMethodAtWidthPosts() {
        // QA-3 contract: exactly-at-width stays accepted.
        Completion comp = openWo("WO-BILLM2");
        String ref = "BILLM2-" + System.nanoTime();
        engine.ar().postPayment(h.customerId(), d("100.00"),
                "M".repeat(30), LocalDateTime.now(), ref,
                List.of(new Allocation(comp.invoiceId(), d("100.00"))));
        assertEquals(1, TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM customer_payments WHERE reference = ?",
                ref));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}
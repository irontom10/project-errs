package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import net.errs.engine.ErrsEngine;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Line-add entry validation (bug-hunt second pass): every WO line
 * table carries a NOT NULL description, so a null description used to
 * reach the column as a raw SQLException and escape as Invariant
 * (500). Each add* must reject null at entry with Validation (400);
 * an empty description stays legal (the toolbar form submits it for
 * blank inputs).
 */
class WorkOrderLineInputTest {

    private Env env;
    private Handles h;
    private ErrsEngine engine;

    @BeforeEach
    void setUp() {
        Env e = TestEnv.newEnv();
        env = e;
        h = e.handles();
        engine = e.engine();
        engine.accounts();
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    @Test
    void nullLineDescriptionsAreValidationNotInvariant() {
        long wo = engine.workOrders().createWo("WO-LINEIN", h.customerId(),
                null, null, null, false, "diag", null);
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addLabor(wo, null, d("1"), d("50"),
                        false, null, null, false));
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addPart(wo, null, null, null, d("1"),
                        d("5"), d("1"), null, null, null, false, false));
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addSublet(wo, null, null, d("1"),
                        BigDecimal.ZERO, false));
        assertThrows(ErrsException.Validation.class, () ->
                engine.workOrders().addCharge(wo, "fee", null, d("1"),
                        false));
        // No line was written by the rejected calls.
        engine.runTx(c -> {
            Long n = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT (SELECT COUNT(*) FROM work_order_labor"
                    + " WHERE work_order_id = ?) + (SELECT COUNT(*)"
                    + " FROM work_order_parts WHERE work_order_id = ?)"
                    + " + (SELECT COUNT(*) FROM work_order_sublets"
                    + " WHERE work_order_id = ?) + (SELECT COUNT(*)"
                    + " FROM work_order_charges WHERE work_order_id = ?)",
                    rs -> rs.getLong(1), wo, wo, wo, wo);
            org.junit.jupiter.api.Assertions.assertEquals(0L, n);
        });
    }

    @Test
    void emptyDescriptionStaysLegal() {
        long wo = engine.workOrders().createWo("WO-LINEIN2",
                h.customerId(), null, null, null, false, "diag", null);
        // The toolbar form submits "" for a blank Description input.
        assertDoesNotThrow(() ->
                engine.workOrders().addLabor(wo, "", d("1"), d("50"),
                        false, null, null, false));
        assertDoesNotThrow(() ->
                engine.workOrders().addCharge(wo, "fee", "", d("1"),
                        false));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}

package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.Map;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsEngine;
import net.errs.engine.ErrsException;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Closed-WO locking (QA fix-wo item 1): once a WO leaves the editable
 * statuses (open/in_progress/waiting), structural and header mutations
 * — assign, punch-side edits, vehicle change, the Edit Current
 * Workorder form, line adds — must fail with State (409), never a
 * silent write or a 500. Text-only notes (complaint, recommendations)
 * stay editable, and reopen unlocks the WO again. Also pins the
 * updateWoEdit partial-form contract: absent fields keep their stored
 * values (the probe that NULLed fixture dates), present-but-blank
 * clears.
 */
class WorkOrderLockTest {

    private Env env;
    private Handles h;
    private ErrsEngine engine;

    @BeforeEach
    void setUp() {
        Env e = TestEnv.newEnv();
        env = e;
        h = e.handles();
        engine = e.engine();
        engine.accounts(); // force account-map load
    }

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    private String status(long woId) {
        return engine.readTx(c -> EngineDb.querySingle(c,
                "SELECT status FROM work_orders WHERE work_order_id = ?",
                rs -> rs.getString(1), woId));
    }

    @Test
    void closedWoBlocksStructuralAndHeaderEditsButKeepsNotes() {
        long wo = engine.workOrders().createWo("WO-LOCK1", h.customerId(),
                null, null, null, false, "diag", null);
        // Lines are fine while the WO is open.
        engine.workOrders().addLabor(wo, "diagnostics", d("1"), d("50"),
                false, null, null, false);
        // complete() moves the WO to 'invoiced'.
        engine.workOrders().complete(wo, false, "CASH", null);
        assertEquals("invoiced", status(wo));

        // Structural + header mutations: State (409), never a write.
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().assignTechnician(wo, null));
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().updateWoEdit(wo,
                        Map.of("salesTaxRate", "8.25")));
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().changeVehicle(wo, null));
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().addSublet(wo, null, "x", d("1"),
                        BigDecimal.ZERO, false));
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().addCharge(wo, "fee", "x", d("1"),
                        false));
        assertThrows(ErrsException.State.class, () ->
                engine.workOrders().addLabor(wo, "late line", d("1"),
                        d("50"), false, null, null, false));
        // The rejected edits left no trace.
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT assigned_employee_id, sales_tax_rate,"
                    + " (SELECT COUNT(*) FROM work_order_labor"
                    + " WHERE work_order_id = ?) AS line_count,"
                    + " (SELECT COUNT(*) FROM work_order_sublets"
                    + " WHERE work_order_id = ?) AS sublets,"
                    + " (SELECT COUNT(*) FROM work_order_charges"
                    + " WHERE work_order_id = ?) AS charges"
                    + " FROM work_orders WHERE work_order_id = ?",
                    wo, wo, wo, wo);
            assertNull(row.get("assigned_employee_id"));
            Object te = row.get("sales_tax_rate");
            assertEquals(0, ((BigDecimal) te).compareTo(BigDecimal.ZERO),
                    "the rejected edit must not change the tax rate");
            assertEquals(1, ((Number) row.get("line_count")).intValue(),
                    "only the pre-close labor line may exist");
            assertEquals(0, ((Number) row.get("sublets")).intValue());
            assertEquals(0, ((Number) row.get("charges")).intValue());
        });

        // Text-only notes stay available on the closed WO (established
        // contract: EnginePortableTest/EngineOnboardingTest parity).
        engine.workOrders().updateComplaint(wo, "complaint still works");
        engine.workOrders().updateRecommendations(wo, "notes still work");
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT complaint, recommendations FROM work_orders"
                    + " WHERE work_order_id = ?", wo);
            assertEquals("complaint still works", row.get("complaint"));
            assertEquals("notes still work", row.get("recommendations"));
        });

        // Reopen unlocks the WO: structural edits work again.
        engine.workOrders().reopen(wo, "lock test");
        assertEquals("open", status(wo));
        engine.workOrders().assignTechnician(wo, null); // unassign is legal
        engine.workOrders().updateWoEdit(wo, Map.of("salesTaxRate", "1"));
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT sales_tax_rate FROM work_orders"
                    + " WHERE work_order_id = ?", wo);
            assertEquals(0, BigDecimal.ONE.compareTo(
                    (BigDecimal) row.get("sales_tax_rate")));
        });
    }

    @Test
    void updateWoEditKeepsAbsentFieldsAndClearsBlankOnes() {
        long wo = engine.workOrders().createWo("WO-LOCK2", h.customerId(),
                null, null, null, false, "diag", null);
        // Full form: every field submitted.
        engine.workOrders().updateWoEdit(wo, Map.of(
                "salesTaxRate", "7",
                "taxExempt", "true",
                "receivedAt", "2026-01-02",
                "requiredAt", "2026-01-05",
                "completedAt", "2026-01-03",
                "odometerIn", "100",
                "odometerOut", "150",
                "poNumber", "PO-1"));
        // Partial submit (the probe shape that used to NULL dates):
        // only the tax rate changes, every absent field survives.
        engine.workOrders().updateWoEdit(wo, Map.of("salesTaxRate", "8.25"));
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT sales_tax_rate, tax_exempt, received_at,"
                    + " required_at, completed_at, odometer_in,"
                    + " odometer_out, purchase_order_reference"
                    + " FROM work_orders WHERE work_order_id = ?", wo);
            assertEquals(0, d("8.25").compareTo(
                    (BigDecimal) row.get("sales_tax_rate")));
            Object exempt = row.get("tax_exempt");
            assertEquals(true, exempt instanceof Boolean b ? b
                    : ((Number) exempt).intValue() != 0,
                    "tax_exempt must survive the partial submit");
            // DATETIME(6) columns come back as date-times; compare the
            // date part.
            assertEquals("2026-01-02",
                    row.get("received_at").toString().substring(0, 10));
            assertEquals("2026-01-05",
                    row.get("required_at").toString().substring(0, 10));
            assertEquals("2026-01-03",
                    row.get("completed_at").toString().substring(0, 10));
            assertEquals(100L, ((Number) row.get("odometer_in")).longValue());
            assertEquals(150L, ((Number) row.get("odometer_out")).longValue());
            assertEquals("PO-1", row.get("purchase_order_reference"));
        });
        // Present-but-blank still clears the column (dialog semantics).
        engine.workOrders().updateWoEdit(wo, Map.of("receivedAt", ""));
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT received_at, completed_at FROM work_orders"
                    + " WHERE work_order_id = ?", wo);
            assertNull(row.get("received_at"));
            assertEquals("2026-01-03",
                    row.get("completed_at").toString().substring(0, 10),
                    "an absent field must survive the blank one");
        });
        // An empty form is a no-op, not a full wipe.
        engine.workOrders().updateWoEdit(wo, Map.of());
        engine.runTx(c -> {
            Map<String, Object> row = EngineDb.queryRow(c,
                    "SELECT completed_at, purchase_order_reference"
                    + " FROM work_orders WHERE work_order_id = ?", wo);
            assertEquals("2026-01-03",
                    row.get("completed_at").toString().substring(0, 10));
            assertEquals("PO-1", row.get("purchase_order_reference"));
        });
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}

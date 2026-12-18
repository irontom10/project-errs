package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import net.errs.engine.closing.DailyClosingService.DaySummary;
import net.errs.engine.estimate.EstimateService.Line;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Estimate conversion (kb/08 §4.2) and daily closing/reconciliation. */
class EngineEstimateClosingTest {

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

    @Test
    void conversionCreatesLinkedWoWithStockDecrement() {
        long est = engine.estimates().createEstimate("EST-1", h.customerId(),
                null, "noise", LocalDate.now().plusDays(30));
        engine.estimates().addLine(est, new Line("labor", null, null,
                "diag", d("2"), d("60"), false));
        engine.estimates().addLine(est, new Line("part", h.partStockId(),
                null, "filter", d("1"), d("25"), true));
        BigDecimal before = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        long wo = engine.estimates().convertToWo(est, "WO-FROM-EST", null,
                d("0.08"));
        BigDecimal after = engine.readTx(c ->
                engine.inventory().onHand(c, h.partStockId()));
        assertEquals(0, before.subtract(d("1")).compareTo(after),
                "conversion must decrement stock at part entry (legacy timing)");
        engine.runTx(c -> {
            Long linked = EngineDb.querySingle(c,
                    "SELECT estimate_id FROM work_orders WHERE work_order_id = ?",
                    rs -> rs.getLong(1), wo);
            assertEquals(est, linked, "conversion must keep the FK (legacy gap)");
            String status = EngineDb.querySingle(c,
                    "SELECT status FROM estimates WHERE estimate_id = ?",
                    rs -> rs.getString(1), est);
            assertEquals("approved", status);
        });
        // totals: labor 120 (non-taxable) + part 25 (taxable) => base 25,
        // tax 2.00, grand total 147.00
        Completion comp = engine.workOrders().complete(wo, false, "CASH", "C");
        assertEquals(0, d("147.00").compareTo(comp.totals().grandTotal()));
    }

    @Test
    void doubleConversionRejected() {
        long est = engine.estimates().createEstimate("EST-2", h.customerId(),
                null, "noise", null);
        engine.estimates().convertToWo(est, "WO-EST2", null, null);
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.estimates().convertToWo(est, "WO-EST2B", null, null));
    }

    @Test
    void estimateLinesLockedAfterConversion() {
        long est = engine.estimates().createEstimate("EST-3", h.customerId(),
                null, "noise", null);
        engine.estimates().convertToWo(est, "WO-EST3", null, null);
        assertThrows(ErrsException.State.class, () ->
                engine.estimates().addLine(est, new Line("fee", null, null,
                        "late", d("1"), d("1"), false)));
    }

    @Test
    void dailyClosingBalancesAndSummarizes() {
        long wo = engine.workOrders().createWo("WO-DC", h.customerId(), null,
                null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("200"), false, null,
                null, false);
        Completion comp = engine.workOrders().complete(wo, true, "CREDIT",
                "13");
        engine.ar().postPayment(h.customerId(), d("200.00"), "CHECK",
                TestEnv.dbNow(), "DC-RCT",
                List.of(new net.errs.engine.ar.ArService.Allocation(
                        comp.invoiceId(), d("200.00"))));
        LocalDate today = TestEnv.dbToday();
        DaySummary s = engine.closing().summarize(today);
        assertEquals(1, s.woCompletedCount());
        assertEquals(0, d("200.00").compareTo(s.woCompletedTotal()));
        assertEquals(1, s.paymentsReceived());
        assertTrue(s.balanced(), "day must balance Dr=Cr");
        // trial balance enforces balance for engine-posted data
        var tb = engine.closing().trialBalance(today.minusDays(1),
                today.plusDays(1), true);
        BigDecimal dr = BigDecimal.ZERO, cr = BigDecimal.ZERO;
        for (var r : tb) {
            dr = dr.add(r.debit());
            cr = cr.add(r.credit());
        }
        assertEquals(0, dr.compareTo(cr));
        Map<String, BigDecimal> mov =
                engine.closing().subledgerMovements(today);
        assertEquals(0, d("200.00").compareTo(mov.get("ar_charges")));
        assertEquals(0, d("200.00").compareTo(mov.get("ar_payments")));
    }

    @Test
    void reopenedWoVoidInvoiceExcludedFromDaySummary() {
        long wo = engine.workOrders().createWo("WO-DCVOID", h.customerId(),
                null, null, null, false, "diag", null);
        engine.workOrders().addLabor(wo, "l", d("1"), d("200"), false, null,
                null, false);
        engine.workOrders().complete(wo, true, "CREDIT", "13");
        // Reopen voids the invoice: the day must not report a completed
        // WO it no longer has (summarize used to count void invoices).
        engine.workOrders().reopen(wo, "customer cancel");
        LocalDate today = TestEnv.dbToday();
        DaySummary s = engine.closing().summarize(today);
        assertEquals(0, s.woCompletedCount(),
                "void (reopened) invoices are not completed WOs");
        assertEquals(0, BigDecimal.ZERO.compareTo(s.woCompletedTotal()),
                "void invoice total must not fund the day, was "
                        + s.woCompletedTotal());
        assertEquals(0, s.invoicesIssued());
        assertTrue(s.balanced(), "close + reversal postings must balance");
    }

    @Test
    void racedDuplicateEstimateNumberIsDuplicateNotInvariant() {
        // Same race class as createWo (bug-hunt-r2): the pre-check is a
        // consistent read that can miss a concurrent same-number commit,
        // and the INSERT then collides on uq_estimate_number. The 1062
        // must map to Duplicate, not Invariant 500. Reproduced
        // deterministically: snapshot the tx, commit the competing row
        // behind it, then create inside the same tx.
        ErrsException[] caught = new ErrsException[1];
        try {
            engine.runTx(c -> {
                assertEquals(0, EngineDb.querySingle(c,
                        "SELECT COUNT(*) FROM estimates"
                        + " WHERE shop_id = ? AND estimate_number = ?",
                        rs -> rs.getInt(1), h.shopId(), "EST-RACE").intValue());
                try (Connection other =
                             engine.db().dataSource().getConnection()) {
                    EngineDb.exec(other,
                            "INSERT INTO estimates (estimate_number,"
                            + " shop_id, customer_id, status)"
                            + " VALUES (?, ?, ?, 'draft')",
                            "EST-RACE", h.shopId(), h.customerId());
                }
                caught[0] = assertThrows(ErrsException.class, () ->
                        engine.estimates().createEstimate("EST-RACE",
                                h.customerId(), null, "race", null));
            });
        } catch (ErrsException.Invariant poisoned) {
            // expected: the nested failure marks the outer tx
            // rollback-only by design (EngineDb.inTx contract)
        }
        assertTrue(caught[0] instanceof ErrsException.Duplicate,
                "raced duplicate must be Duplicate, got " + caught[0]);
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}

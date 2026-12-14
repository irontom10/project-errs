package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import net.errs.engine.ap.ApService.Allocation;
import net.errs.engine.ap.ApService.BillLine;
import net.errs.engine.workorder.WorkOrderService.Completion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** AR payment allocation and AP bill/payment integrity (kb/08 §5.5, §6). */
class EngineArApTest {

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

    // ---- AR ----------------------------------------------------------------

    @Test
    void paymentAllocationNetsInvoiceToPaid() {
        Completion comp = openWo("WO-ARPAY");
        engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                LocalDateTime.now(), "RCT-1",
                List.of(new net.errs.engine.ar.ArService.Allocation(comp.invoiceId(), d("100.00"))));
        engine.runTx(c -> {
            String status = EngineDb.querySingle(c,
                    "SELECT status FROM invoices WHERE invoice_id = ?",
                    rs -> rs.getString(1), comp.invoiceId());
            assertEquals("paid", status);
            BigDecimal bal = engine.ar().customerBalance(c, h.customerId());
            assertEquals(0, BigDecimal.ZERO.compareTo(bal),
                    "derived balance must net to zero, was " + bal);
        });
    }

    @Test
    void overAllocationRejected() {
        Completion comp = openWo("WO-AROVER");
        assertThrows(ErrsException.Invariant.class, () ->
                engine.ar().postPayment(h.customerId(), d("150.00"), "CHECK",
                        LocalDateTime.now(), "RCT-2",
                        List.of(new net.errs.engine.ar.ArService.Allocation(comp.invoiceId(),
                                d("150.00")))));
    }

    @Test
    void allocationSumMustEqualPayment() {
        Completion comp = openWo("WO-ARSUM");
        assertThrows(ErrsException.Validation.class, () ->
                engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                        LocalDateTime.now(), "RCT-3",
                        List.of(new net.errs.engine.ar.ArService.Allocation(comp.invoiceId(), d("60.00")))));
    }

    @Test
    void paymentReplayRejected() {
        Completion comp = openWo("WO-ARREPLAY");
        engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                LocalDateTime.now(), "RCT-SAME",
                List.of(new net.errs.engine.ar.ArService.Allocation(comp.invoiceId(), d("100.00"))));
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                        LocalDateTime.now(), "RCT-SAME",
                        List.of(new net.errs.engine.ar.ArService.Allocation(comp.invoiceId(),
                                d("100.00")))));
    }

    @Test
    void nullPaymentReferenceRejectedAtEntry() {
        // A NULL reference used to slip past the duplicate pre-check
        // (SQL NULL semantics) and the (shop_id, reference) unique key,
        // colliding later on the shared "PAYMENT-<null>" journal source
        // with a misleading Duplicate. Require the idempotency key.
        Completion comp = openWo("WO-ARNULLREF");
        assertThrows(ErrsException.Validation.class, () ->
                engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                        LocalDateTime.now(), null,
                        List.of(new net.errs.engine.ar.ArService.Allocation(
                                comp.invoiceId(), d("100.00")))));
    }

    @Test
    void refundIsExplicitlyUnsupported() {
        assertThrows(ErrsException.State.class, () ->
                engine.ar().refund(h.customerId(), d("10.00"), "test"));
    }

    // ---- AP ----------------------------------------------------------------

    @Test
    void billPostsBalancedAndPaymentNetsBalance() {
        var bill = engine.ap().postBill(h.vendorId(), null, "VIN-1",
                LocalDate.now(), LocalDate.now().plusDays(30),
                List.of(new BillLine(null, h.partStockId(), "widgets",
                        d("2"), d("12.50"))));
        assertEquals(0, d("25.00").compareTo(bill.total()));
        engine.runTx(c -> {
            var bal = EngineDb.queryRow(c,
                    "SELECT COALESCE(SUM(debit),0) dr, COALESCE(SUM(credit),0) cr"
                    + " FROM journal_lines WHERE journal_entry_id = ?",
                    bill.journalEntryId());
            assertEquals(0, ((BigDecimal) bal.get("dr"))
                    .compareTo((BigDecimal) bal.get("cr")));
        });
        engine.ap().payBills(h.vendorId(), d("25.00"), "CHECK",
                LocalDateTime.now(), "VPAY-1",
                List.of(new Allocation(bill.vendorBillId(), d("25.00"))));
        engine.runTx(c -> {
            BigDecimal bal = engine.ap().vendorBalance(c, h.vendorId());
            assertEquals(0, BigDecimal.ZERO.compareTo(bal),
                    "vendor balance must net to zero, was " + bal);
            String status = EngineDb.querySingle(c,
                    "SELECT status FROM vendor_bills WHERE vendor_bill_id = ?",
                    rs -> rs.getString(1), bill.vendorBillId());
            assertEquals("paid", status);
        });
    }

    @Test
    void billOverPaymentAllocationRejected() {
        var bill = engine.ap().postBill(h.vendorId(), null, "VIN-2",
                LocalDate.now(), null,
                List.of(new BillLine(null, null, "svc", d("1"), d("40.00"))));
        assertThrows(ErrsException.Invariant.class, () ->
                engine.ap().payBills(h.vendorId(), d("50.00"), "CHECK",
                        LocalDateTime.now(), "VPAY-2",
                        List.of(new Allocation(bill.vendorBillId(),
                                d("50.00")))));
    }

    @Test
    void apPaymentReplayRejected() {
        var bill = engine.ap().postBill(h.vendorId(), null, "VIN-3",
                LocalDate.now(), null,
                List.of(new BillLine(null, null, "svc", d("1"), d("10.00"))));
        engine.ap().payBills(h.vendorId(), d("10.00"), "CHECK",
                LocalDateTime.now(), "VPAY-SAME",
                List.of(new Allocation(bill.vendorBillId(), d("10.00"))));
        assertThrows(ErrsException.Duplicate.class, () ->
                engine.ap().payBills(h.vendorId(), d("10.00"), "CHECK",
                        LocalDateTime.now(), "VPAY-SAME",
                        List.of(new Allocation(bill.vendorBillId(),
                                d("10.00")))));
    }

    @Test
    void orphanBillPaymentImpossibleByForeignKey() {
        // allocations reference bills by FK; paying a nonexistent bill must
        // fail cleanly (legacy orphan class: 64/78 rows, kb/08 §5.5)
        assertThrows(Exception.class, () ->
                engine.ap().payBills(h.vendorId(), d("5.00"), "CHECK",
                        LocalDateTime.now(), "VPAY-ORPH",
                        List.of(new Allocation(999999999L, d("5.00")))));
        // and no payment row survived the failed transaction
        Long n = TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM vendor_payments WHERE reference = ?",
                "VPAY-ORPH");
        assertEquals(0, n);
    }
}

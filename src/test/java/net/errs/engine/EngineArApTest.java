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
import org.junit.jupiter.api.AfterEach;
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
        // Caller error, same class as the AP ceiling (9c91dcb) and the
        // intra-payment duplicate: Validation (400), not Invariant (500).
        // Unique reference: the shared disposable DB persists across runs.
        String ref = "AROVER-" + System.nanoTime();
        assertThrows(ErrsException.Validation.class, () ->
                engine.ar().postPayment(h.customerId(), d("150.00"), "CHECK",
                        LocalDateTime.now(), ref,
                        List.of(new net.errs.engine.ar.ArService.Allocation(comp.invoiceId(),
                                d("150.00")))));
        // Rollback: the failed payment must leave no trace — no payment
        // row, no allocation, no half journal entry.
        assertEquals(0, TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM customer_payments WHERE reference = ?",
                ref));
        assertEquals(0, TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM journal_entries WHERE source_reference = ?",
                "PAYMENT-" + ref));
    }

    @Test
    void arReferenceWidthCapExactlyAtWidthAccepted() {
        // QA-3 width contract: the derived journal key is
        // "PAYMENT-" + reference (8 chars) into VARCHAR(120) — a
        // 112-char reference fits exactly and must post.
        Completion comp = openWo("WO-ARWIDTH");
        String suffix = String.valueOf(System.nanoTime());
        String ref = "R".repeat(112 - suffix.length()) + suffix;
        assertEquals(112, ref.length());
        engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                LocalDateTime.now(), ref,
                List.of(new net.errs.engine.ar.ArService.Allocation(
                        comp.invoiceId(), d("100.00"))));
        assertEquals(1, TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM customer_payments WHERE reference = ?",
                ref));
    }

    @Test
    void arReferenceOverWidthIsValidation() {
        // 113 chars + "PAYMENT-" would overflow source_reference
        // VARCHAR(120): reject at entry as Validation, not a DB
        // Invariant 500 (mirrors AP's 105 cap, 8-char key).
        Completion comp = openWo("WO-ARWIDE");
        assertThrows(ErrsException.Validation.class, () ->
                engine.ar().postPayment(h.customerId(), d("100.00"), "CHECK",
                        LocalDateTime.now(), "R".repeat(113),
                        List.of(new net.errs.engine.ar.ArService.Allocation(
                                comp.invoiceId(), d("100.00")))));
        assertEquals(0, TestEnv.queryLong(engine.db().dataSource(),
                "SELECT COUNT(*) FROM customer_payments"
                + " WHERE LENGTH(reference) > 112"));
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
    void sameInvoiceTwiceInOnePaymentIsValidation() {
        // PK (customer_payment_id, invoice_id): a second allocation row
        // for the same invoice in one payment hit 1062 and surfaced as
        // Invariant 500 "database failure" instead of Validation. payId
        // is fresh, so the collision can only be an intra-list duplicate.
        Completion comp = openWo("WO-AR2X");
        assertThrows(ErrsException.Validation.class, () ->
                engine.ar().postPayment(h.customerId(), d("20.00"), "CHECK",
                        LocalDateTime.now(), "RCT-2X",
                        List.of(
                                new net.errs.engine.ar.ArService.Allocation(
                                        comp.invoiceId(), d("10.00")),
                                new net.errs.engine.ar.ArService.Allocation(
                                        comp.invoiceId(), d("10.00")))));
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
        // Caller error, same class as 7bd63f7 (intra-payment duplicate):
        // Validation, not Invariant.
        assertThrows(ErrsException.Validation.class, () ->
                engine.ap().payBills(h.vendorId(), d("50.00"), "CHECK",
                        LocalDateTime.now(), "VPAY-2",
                        List.of(new Allocation(bill.vendorBillId(),
                                d("50.00")))));
    }

    @Test
    void negativeBillLineCostRejectedAtEntry() {
        // Negative unit cost used to flow into a negative subtotal and
        // hit JournalPoster.validateLines as Invariant 500; credit memos
        // are unsupported (like refunds), so reject at entry.
        assertThrows(ErrsException.Validation.class, () ->
                engine.ap().postBill(h.vendorId(), null, "VIN-NEG",
                        LocalDate.now(), null,
                        List.of(new BillLine(null, null, "svc", d("1"),
                                d("-40.00")))));
    }

    @Test
    void zeroTotalBillRejectedAtEntry() {
        // Zero subtotal: the journal cannot carry zero lines (legacy
        // defect class kb/08 §5.3), so validateLines would raise
        // Invariant — reject at entry instead.
        assertThrows(ErrsException.Validation.class, () ->
                engine.ap().postBill(h.vendorId(), null, "VIN-ZERO",
                        LocalDate.now(), null,
                        List.of(new BillLine(null, null, "svc", d("1"),
                                BigDecimal.ZERO))));
    }

    @Test
    void sameBillTwiceInOnePaymentIsValidation() {
        // PK (vendor_payment_id, vendor_bill_id): same class as AR — a
        // duplicated bill in one payment's allocations surfaced as
        // Invariant 500 instead of Validation.
        var bill = engine.ap().postBill(h.vendorId(), null, "VIN-2X",
                LocalDate.now(), LocalDate.now().plusDays(30),
                List.of(new BillLine(null, h.partStockId(), "widgets",
                        d("2"), d("12.50"))));
        assertThrows(ErrsException.Validation.class, () ->
                engine.ap().payBills(h.vendorId(), d("20.00"), "CHECK",
                        LocalDateTime.now(), "VPAY-2X",
                        List.of(new Allocation(bill.vendorBillId(),
                                d("10.00")),
                                new Allocation(bill.vendorBillId(),
                                d("10.00")))));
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

    @AfterEach
    void closeFixtures() {
        TestEnv.closeAll(env);
    }
}

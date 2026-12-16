package net.errs.engine.ap;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.gl.JournalPoster;
import net.errs.engine.gl.JournalPoster.Line;
import net.errs.engine.gl.JournalPoster.Request;
import net.errs.engine.inventory.InventoryService;

/**
 * Accounts payable: vendor bills and payments (kb/08 §5.5).
 *
 * <p>Corrections vs legacy:
 * <ul>
 *   <li>bill posting is a real double entry (Dr configured expense/asset
 *       slot, Cr AP) instead of the legacy net-zero "AP Total Amount
 *       Debit/Credit" marker pair with zero values;</li>
 *   <li>payments allocate to bills by FK rows with per-bill cumulative
 *       ceiling — orphaned payments (64/78 legacy rows) are impossible by
 *       construction (errs_db_2_0 FKs + engine validation);</li>
 *   <li>header Paid field drift (legacy head 219) impossible: balance is
 *       derived from allocations;</li>
 *   <li>PO receipt increments stock via inventory movements (legacy "Qty
 *       Rec" parity) while "Receive All" marker-only behavior is NOT
 *       reproduced.</li>
 * </ul>
 */
public final class ApService {

    /** Bill line input. */
    public record BillLine(Long purchaseOrderLineId, Long partId,
                           String description, BigDecimal quantity,
                           BigDecimal unitCost) {}

    /** Payment application to a bill. */
    public record Allocation(long vendorBillId, BigDecimal amount) {}

    public record BillResult(long vendorBillId, long journalEntryId,
                             BigDecimal total) {}

    public record PaymentResult(long vendorPaymentId, long journalEntryId,
                                BigDecimal amount) {}

    private final EngineDb db;
    private final long shopId;
    private volatile AccountMap accounts;
    private final JournalPoster poster;
    private final InventoryService inventory;

    public ApService(EngineDb db, long shopId, AccountMap accounts,
                     JournalPoster poster, InventoryService inventory) {
        this.db = db;
        this.shopId = shopId;
        this.accounts = accounts;
        this.poster = poster;
        this.inventory = inventory;
    }

    /** Late-set by ErrsEngine facade after lazy account-map load. */
    public void setAccounts(AccountMap accounts) {
        this.accounts = accounts;
    }

    /**
     * Post a vendor bill. Debit slot: {@code apExpense} (deployment
     * configures expense vs asset account — no silent fallback).
     */
    public BillResult postBill(long vendorId, Long purchaseOrderId,
                               String vendorInvoiceNumber, LocalDate billDate,
                               LocalDate dueDate, List<BillLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new ErrsException.Validation("bill requires lines");
        }
        return db.inTx(conn -> {
            BigDecimal subtotal = BigDecimal.ZERO;
            for (BillLine l : lines) {
                if (l.quantity() == null || l.quantity().signum() <= 0) {
                    throw new ErrsException.Validation("bill line qty must be > 0");
                }
                if (l.unitCost() != null && l.unitCost().signum() < 0) {
                    // A negative unit cost flows into a negative subtotal
                    // and reaches JournalPoster.validateLines as Invariant
                    // 500 — a caller error. Credit memos are unsupported
                    // (like refunds), so reject at entry.
                    throw new ErrsException.Validation(
                            "bill line unit cost must be >= 0");
                }
                // line_total DECIMAL(19,4): a max-width qty x max-width
                // cost overflows the product even when both inputs fit
                // the module caps — caller error, reject at entry.
                BigDecimal lineTotal = Money.fitWidth(
                        Money.product(l.quantity(), Money.nz(l.unitCost())),
                        19, 4, "bill line total");
                subtotal = subtotal.add(lineTotal);
            }
            subtotal = Money.round2(subtotal);
            if (subtotal.signum() <= 0) {
                // Zero total: the journal cannot carry zero lines (legacy
                // defect class kb/08 §5.3), so validateLines would raise
                // Invariant — reject at entry instead.
                throw new ErrsException.Validation("bill total must be > 0");
            }
            long billId = EngineDb.insertReturnKey(conn,
                    "INSERT INTO vendor_bills (shop_id, vendor_id,"
                    + " purchase_order_id, vendor_invoice_number, bill_date,"
                    + " due_date, status, subtotal, tax_amount, total_amount)"
                    + " VALUES (?, ?, ?, ?, ?, ?, 'posted', ?, 0, ?)",
                    shopId, vendorId, purchaseOrderId, vendorInvoiceNumber,
                    java.sql.Date.valueOf(billDate),
                    dueDate == null ? null : java.sql.Date.valueOf(dueDate),
                    subtotal, subtotal);
            int lineNo = 0;
            for (BillLine l : lines) {
                EngineDb.exec(conn,
                        "INSERT INTO vendor_bill_lines (vendor_bill_id,"
                        + " line_number, purchase_order_line_id, part_id,"
                        + " description, quantity, unit_cost, line_total)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        billId, ++lineNo, l.purchaseOrderLineId(), l.partId(),
                        l.description(), l.quantity(), l.unitCost(),
                        Money.product(l.quantity(), Money.nz(l.unitCost())));
            }
            long entryId = poster.post(conn, new Request(billDate,
                    "vendor_bill", "BILL-" + billId,
                    "Vendor bill " + vendorInvoiceNumber,
                    List.of(
                            Line.dr(accounts.accountFor("apExpense"), subtotal,
                                    "Bill " + vendorInvoiceNumber),
                            Line.cr(accounts.accountFor(AccountMap.ACCOUNTS_PAYABLE),
                                    subtotal, "AP " + vendorInvoiceNumber))));
            return new BillResult(billId, entryId, subtotal);
        });
    }

    /** Receive a PO line into stock (inventory movement, legacy parity). */
    public void receivePoLine(Connection conn, long purchaseOrderLineId,
                              BigDecimal quantity) {
        try {
            var row = EngineDb.queryRow(conn,
                    "SELECT po.part_id, po.unit_cost, po.description"
                    + " FROM purchase_order_lines po WHERE po.purchase_order_line_id = ?",
                    purchaseOrderLineId);
            if (row == null) {
                throw new ErrsException.Validation(
                        "unknown PO line " + purchaseOrderLineId);
            }
            Object partId = row.get("part_id");
            if (partId == null) {
                throw new ErrsException.Validation(
                        "PO line has no part reference: " + purchaseOrderLineId);
            }
            inventory.receivePoLine(conn, ((Number) partId).longValue(),
                    quantity, purchaseOrderLineId,
                    (BigDecimal) row.get("unit_cost"));
        } catch (ErrsException e) {
            throw e;
        } catch (Exception e) {
            throw new ErrsException.Invariant("PO receipt failed", e);
        }
    }

    /**
     * Pay vendor bills. @param reference idempotency key (replay =>
     * Duplicate). Dr AP / Cr Checking.
     */
    public PaymentResult payBills(long vendorId, BigDecimal amount,
                                  String method, LocalDateTime paidAt,
                                  String reference, List<Allocation> allocations) {
        if (amount == null || Money.round2(amount).signum() <= 0) {
            throw new ErrsException.Validation("payment amount must be > 0");
        }
        if (reference == null) {
            // Same idempotency-key contract as ArService.postPayment:
            // a NULL key bypasses the duplicate pre-check and the
            // (shop_id, reference) unique key.
            throw new ErrsException.Validation(
                    "payment reference required (idempotency key)");
        }
        if (allocations == null || allocations.isEmpty()) {
            throw new ErrsException.Validation(
                    "payment requires at least one bill allocation");
        }
        BigDecimal allocSum = BigDecimal.ZERO;
        for (Allocation allocation : allocations) {
            if (allocation == null || allocation.amount() == null
                    || Money.round2(allocation.amount()).signum() <= 0) {
                throw new ErrsException.Validation("allocation amount must be > 0");
            }
            allocSum = allocSum.add(Money.round2(allocation.amount()));
        }
        if (allocSum.compareTo(Money.round2(amount)) != 0) {
            throw new ErrsException.Validation(
                    "allocations sum " + allocSum + " != payment " + amount);
        }
        return db.inTx(conn -> {
            Long dup = EngineDb.querySingle(conn,
                    "SELECT vendor_payment_id FROM vendor_payments"
                    + " WHERE shop_id = ? AND reference = ?",
                    rs -> rs.getLong(1), shopId, reference);
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "payment reference already used: " + reference);
            }
            long payId;
            try {
                payId = EngineDb.insertReturnKey(conn,
                        "INSERT INTO vendor_payments (shop_id, vendor_id,"
                        + " amount, paid_at, payment_method, reference)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                        shopId, vendorId, Money.round2(amount),
                        java.sql.Timestamp.valueOf(paidAt), method,
                        reference);
            } catch (SQLException e) {
                if (e.getErrorCode() == 1062) {
                    throw new ErrsException.Duplicate(
                            "payment reference already used: " + reference);
                }
                throw new ErrsException.Invariant("payment insert failed", e);
            }
            for (Allocation a : allocations) {
                allocateBill(conn, payId, vendorId, a);
            }
            long entryId = poster.post(conn, new Request(
                    paidAt.toLocalDate(), "vendor_payment",
                    "VENDOR-PAYMENT-" + reference,
                    "Vendor payment " + reference,
                    List.of(
                            Line.dr(accounts.accountFor(AccountMap.ACCOUNTS_PAYABLE),
                                    Money.round2(amount),
                                    "AP application " + reference),
                            Line.cr(accounts.accountFor(AccountMap.CHECKING),
                                    Money.round2(amount),
                                    "Disbursement " + reference))));
            return new PaymentResult(payId, entryId, Money.round2(amount));
        });
    }

    private void allocateBill(Connection conn, long payId, long vendorId,
                              Allocation a) throws SQLException {
        var bill = EngineDb.queryRow(conn,
                "SELECT vendor_bill_id, vendor_id, status, total_amount"
                + " FROM vendor_bills WHERE shop_id = ? AND vendor_bill_id = ? FOR UPDATE",
                shopId, a.vendorBillId());
        if (bill == null) {
            throw new ErrsException.Validation(
                    "unknown vendor bill " + a.vendorBillId());
        }
        if (((Number) bill.get("vendor_id")).longValue() != vendorId) {
            throw new ErrsException.Validation(
                    "bill " + a.vendorBillId() + " belongs to another vendor");
        }
        String status = (String) bill.get("status");
        if (!List.of("posted", "paid").contains(status)) {
            throw new ErrsException.State(
                    "bill " + a.vendorBillId() + " not payable (status "
                    + status + ")");
        }
        BigDecimal total = (BigDecimal) bill.get("total_amount");
        // The duplicate check may have established an older REPEATABLE READ
        // snapshot. Read current allocations after locking the parent row.
        BigDecimal already = EngineDb.queryList(conn,
                "SELECT amount FROM vendor_payment_allocations"
                + " WHERE vendor_bill_id = ? FOR UPDATE", rs -> rs.getBigDecimal(1),
                a.vendorBillId()).stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal ceiling = total.subtract(Money.nz(already));
        if (Money.round2(a.amount()).compareTo(ceiling) > 0) {
            // Caller error, same class as the intra-payment duplicate
            // reclassification (7bd63f7): the allocation exceeds what
            // the bill can absorb — Validation, not Invariant.
            throw new ErrsException.Validation(
                    "allocation " + a.amount() + " exceeds remaining balance "
                    + ceiling + " of bill " + a.vendorBillId());
        }
        try {
            EngineDb.exec(conn,
                    "INSERT INTO vendor_payment_allocations"
                    + " (vendor_payment_id, vendor_bill_id, vendor_id, amount)"
                    + " VALUES (?, ?, ?, ?)",
                    payId, a.vendorBillId(), vendorId, Money.round2(a.amount()));
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) {
                // PK (vendor_payment_id, vendor_bill_id): the same bill
                // listed twice in one payment's allocations. payId is
                // fresh, so only an intra-list duplicate can collide —
                // a caller error (Validation), not an invariant violation.
                throw new ErrsException.Validation(
                        "bill " + a.vendorBillId()
                        + " already allocated in this payment");
            }
            throw new ErrsException.Invariant(
                    "allocation insert failed", e);
        }
        if (Money.nz(already).add(Money.round2(a.amount())).compareTo(total) >= 0) {
            EngineDb.exec(conn,
                    "UPDATE vendor_bills SET status = 'paid'"
                    + " WHERE vendor_bill_id = ?", a.vendorBillId());
        }
    }

    /** Derived vendor balance: posted+paid bills − allocations. */
    /** Shared balance expression for engine reads and SQL list sorting.
     * vendorKey is a trusted SQL expression supplied by Java, never HTTP. */
    public static String vendorBalanceSql(String vendorKey, long shopId) {
        return "((SELECT COALESCE(SUM(b.total_amount),0) FROM vendor_bills b"
                + " WHERE b.vendor_id=" + vendorKey + " AND b.shop_id=" + shopId
                + " AND b.status IN ('posted','paid'))"
                + " - (SELECT COALESCE(SUM(p.amount),0) FROM vendor_payments p"
                + " WHERE p.vendor_id=" + vendorKey + " AND p.shop_id=" + shopId + "))";
    }

    public BigDecimal vendorBalance(Connection conn, long vendorId) {
        try {
            return Money.nz(EngineDb.querySingle(conn,
                    "SELECT " + vendorBalanceSql("?",shopId),
                    rs -> rs.getBigDecimal(1),vendorId,vendorId));
        } catch (Exception e) {
            throw new ErrsException.Invariant("vendor balance query failed", e);
        }
    }
}

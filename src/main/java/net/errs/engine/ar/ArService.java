package net.errs.engine.ar;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import net.errs.engine.AccountMap;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineDb.RowMapper;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.gl.JournalPoster;
import net.errs.engine.gl.JournalPoster.Line;
import net.errs.engine.gl.JournalPoster.Request;

/**
 * Accounts receivable: charges are created by WO close-out
 * ({@link net.errs.engine.workorder.WorkOrderService}); this service owns
 * payment receipt and allocation (kb/08 §6).
 *
 * <p>Model corrections vs legacy:
 * <ul>
 *   <li>customer balance is DERIVED (issued invoices − allocations), never
 *       a mutable AmtDue field (legacy tblARPaymentHeader.AmtDue could and
 *       did drift — head 6 accumulated 8,392 details over years);</li>
 *   <li>allocations reference invoices by FK with per-invoice cumulative
 *       ceiling (legacy slot array had no ceiling; over-application was
 *       possible — corrected, allocation over balance => Validation,
 *       matching the AP ceiling reclassification 9c91dcb);</li>
 *   <li>payment receipt posts a REAL double entry (Dr Checking / Cr AR);
 *       legacy appended net-zero "Payments Cr" marker rows to the charge
 *       batch (kb/08 §5.3) — not reproduced;</li>
 *   <li>sequential-slot semantics are replaced by allocation rows; order
 *       within one payment is preserved by allocation order.</li>
 * </ul>
 *
 * <p>Refunds/credits: NOT implemented (unresolved legacy behavior, O7).
 * {@link #refund} throws an explicit unsupported-operation error rather
 * than inventing semantics.
 */
public final class ArService {

    /** One invoice application within a payment. */
    public record Allocation(long invoiceId, BigDecimal amount) {}

    public record PaymentResult(long paymentId, long journalEntryId,
                                BigDecimal amount) {}

    private final EngineDb db;
    private final long shopId;
    private volatile AccountMap accounts;
    private final JournalPoster poster;

    public ArService(EngineDb db, long shopId, AccountMap accounts,
                     JournalPoster poster) {
        this.db = db;
        this.shopId = shopId;
        this.accounts = accounts;
        this.poster = poster;
    }

    /** Late-set by ErrsEngine facade after lazy account-map load. */
    public void setAccounts(AccountMap accounts) {
        this.accounts = accounts;
    }

    /**
     * Receive a customer payment and allocate it.
     *
     * @param reference caller-supplied receipt reference; used as the
     *                  idempotency key (replay => Duplicate)
     */
    public PaymentResult postPayment(long customerId, BigDecimal amount,
                                     String method, LocalDateTime receivedAt,
                                     String reference,
                                     List<Allocation> allocations) {
        if (amount == null || Money.round2(amount).signum() <= 0) {
            throw new ErrsException.Validation("payment amount must be > 0");
        }
        if (reference == null) {
            // The reference is the idempotency key. A NULL key silently
            // bypasses the duplicate pre-check (SQL NULL semantics) and
            // the (shop_id, reference) unique key, and every
            // NULL-reference payment would collide on the same
            // "PAYMENT-<null>" journal source. Require it at entry.
            throw new ErrsException.Validation(
                    "payment reference required (idempotency key)");
        }
        // Effective width is the derived journal key, not the column:
        // the payment journal writes source_reference = "PAYMENT-" +
        // ref into VARCHAR(120) — 8 + 112 = 120 exactly (QA-3
        // contract: exactly-at-width accepted, over-width Validation
        // before the DB can raise an Invariant; mirrors AP's 105 cap).
        if (reference.length() > 112) {
            throw new ErrsException.Validation(
                    "payment reference too long (max 112 characters)");
        }
        // QA F4 width sweep: customer_payments.payment_method is
        // VARCHAR(30) in BOTH schemas (portable-v1.sql + errs_db_2),
        // and every caller (Accounting API/page, WorkOrderPageController
        // frmPayments) passes method through uncapped — over-width hit
        // MySQL 1406 as Invariant 500. Cap at the engine edge with the
        // house message (mirrors AP's module-level 30 cap). Exactly-at-
        // width stays accepted (QA-3 contract).
        if (method != null && method.length() > 30) {
            throw new ErrsException.Validation(
                    "payment method too long (max 30 characters)");
        }
        if (allocations == null || allocations.isEmpty()) {
            throw new ErrsException.Validation(
                    "payment requires at least one invoice allocation");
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
                    "allocations sum " + allocSum + " != payment " + amount
                    + " (strict mode; refunds unsupported)");
        }
        return db.inTx(conn -> {
            Long dup = EngineDb.querySingle(conn,
                    "SELECT customer_payment_id FROM customer_payments"
                    + " WHERE shop_id = ? AND reference = ?",
                    rs -> rs.getLong(1), shopId, reference);
            if (dup != null) {
                throw new ErrsException.Duplicate(
                        "payment reference already received: " + reference);
            }
            // QA-8 FK-existence sweep: the customer ref was validated
            // nowhere — a well-formed but nonexistent customerId fell
            // through to the FK violation (fk_customer_payment_
            // customer) and surfaced as Invariant 500 ("payment insert
            // failed"). Existence only (QA-5/F7 convention); the
            // allocation invoice refs are validated in allocateOne.
            requireRef(conn, "customers", "customer_id",
                    customerId, "customer");
            long payId;
            try {
                payId = EngineDb.insertReturnKey(conn,
                        "INSERT INTO customer_payments (shop_id,"
                        + " customer_id, payment_kind, payment_method,"
                        + " amount, received_at, reference) VALUES"
                        + " (?, ?, 'receipt', ?, ?, ?, ?)",
                        shopId, customerId, method, Money.round2(amount),
                        java.sql.Timestamp.valueOf(receivedAt), reference);
            } catch (SQLException e) {
                if (e.getErrorCode() == 1062) {
                    // unique (shop_id, reference): a concurrent duplicate
                    // submission won the race — idempotent outcome
                    throw new ErrsException.Duplicate(
                            "payment reference already received: "
                            + reference);
                }
                throw new ErrsException.Invariant("payment insert failed", e);
            }
            for (Allocation a : allocations) {
                allocateOne(conn, payId, customerId, a);
            }
            long entryId = poster.post(conn, new Request(
                    receivedAt.toLocalDate(), "customer_payment",
                    "PAYMENT-" + reference,
                    "Customer payment " + reference,
                    List.of(
                            Line.dr(accounts.accountFor(AccountMap.CHECKING),
                                    Money.round2(amount),
                                    "Receipt " + reference),
                            Line.cr(accounts.accountFor(AccountMap.ACCOUNTS_RECEIVABLE),
                                    Money.round2(amount),
                                    "AR application " + reference))));
            return new PaymentResult(payId, entryId, Money.round2(amount));
        });
    }

    /** QA-8 FK-existence sweep: edge-validate an FK reference before
     *  INSERT — a well-formed but nonexistent reference used to
     *  surface as an Invariant 500 from the raw constraint violation.
     *  Existence only; mirrors the WorkOrderService/EstimateService/
     *  EmployeesService requireRef convention. */
    private static void requireRef(java.sql.Connection conn, String table,
            String pk, long id, String label) throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM " + table + " WHERE " + pk + " = ?",
                rs -> rs.getLong(1), id);
        if (n == null || n == 0) {
            throw new ErrsException.Validation(label + " not found");
        }
    }

    private void allocateOne(Connection conn, long payId, long customerId,
                             Allocation a) throws SQLException {
        var inv = EngineDb.queryRow(conn,
                "SELECT invoice_id, customer_id, status, total_amount"
                + " FROM invoices WHERE shop_id = ? AND invoice_id = ? FOR UPDATE",
                shopId, a.invoiceId());
        if (inv == null) {
            throw new ErrsException.Validation(
                    "unknown invoice " + a.invoiceId());
        }
        if (((Number) inv.get("customer_id")).longValue() != customerId) {
            throw new ErrsException.Validation(
                    "invoice " + a.invoiceId() + " belongs to another customer");
        }
        String status = (String) inv.get("status");
        if (!List.of("issued", "paid").contains(status)) {
            throw new ErrsException.State(
                    "invoice " + a.invoiceId() + " not payable (status "
                    + status + ")");
        }
        BigDecimal total = (BigDecimal) inv.get("total_amount");
        // The duplicate check may have established an older REPEATABLE READ
        // snapshot. Read current allocations after locking the parent row.
        BigDecimal already = EngineDb.queryList(conn,
                "SELECT amount FROM customer_payment_allocations"
                + " WHERE invoice_id = ? FOR UPDATE", rs -> rs.getBigDecimal(1),
                a.invoiceId()).stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal ceiling = total.subtract(Money.nz(already));
        if (Money.round2(a.amount()).compareTo(ceiling) > 0) {
            // Caller error, same class as the AP ceiling (9c91dcb):
            // Validation (400), not Invariant (500).
            throw new ErrsException.Validation(
                    "allocation " + a.amount() + " exceeds remaining balance "
                    + ceiling + " of invoice " + a.invoiceId());
        }
        try {
            EngineDb.exec(conn,
                    "INSERT INTO customer_payment_allocations"
                    + " (customer_payment_id, invoice_id, customer_id, amount)"
                    + " VALUES (?, ?, ?, ?)",
                    payId, a.invoiceId(), customerId, Money.round2(a.amount()));
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) {
                // PK (customer_payment_id, invoice_id): the same invoice
                // listed twice in one payment's allocations. payId is
                // fresh, so only an intra-list duplicate can collide —
                // a caller error (Validation), not an invariant violation.
                throw new ErrsException.Validation(
                        "invoice " + a.invoiceId()
                        + " already allocated in this payment");
            }
            throw new ErrsException.Invariant(
                    "allocation insert failed", e);
        }
        BigDecimal after = Money.nz(already).add(Money.round2(a.amount()));
        if (after.compareTo(total) >= 0) {
            EngineDb.exec(conn,
                    "UPDATE invoices SET status = 'paid' WHERE invoice_id = ?",
                    a.invoiceId());
        }
    }

    /** Derived customer AR balance: issued+paid invoices − allocations. */
    public BigDecimal customerBalance(Connection conn, long customerId) {
        try {
            BigDecimal charges = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(total_amount), 0) FROM invoices"
                    + " WHERE shop_id = ? AND customer_id = ? AND status IN ('issued','paid')",
                    rs -> rs.getBigDecimal(1), shopId, customerId);
            BigDecimal payments = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(cp.amount), 0)"
                    + " FROM customer_payments cp WHERE cp.shop_id = ? AND cp.customer_id = ?",
                    rs -> rs.getBigDecimal(1), shopId, customerId);
            return Money.nz(charges).subtract(Money.nz(payments));
        } catch (Exception e) {
            throw new ErrsException.Invariant("balance query failed", e);
        }
    }

    /** Trusted SQL mirror of {@link #customerBalance(Connection, long)}
     *  for the shared list grid (lists-r3 integrator pass; mirrors the
     *  ApService.vendorBalanceSql precedent): issued+paid invoices minus
     *  customer payments, shop-scoped, keyed on a customer SQL
     *  expression so it sorts/filters over the whole list. Keep in step
     *  with {@link #customerBalance(Connection, long)} — the grid tests
     *  assert the two agree. */
    public static String customerBalanceSql(String customerKey, long shopId) {
        return "((SELECT COALESCE(SUM(i.total_amount), 0) FROM invoices i"
                + " WHERE i.customer_id = " + customerKey
                + " AND i.shop_id = " + shopId
                + " AND i.status IN ('issued','paid'))"
                + " - (SELECT COALESCE(SUM(cp.amount), 0)"
                + " FROM customer_payments cp WHERE cp.customer_id = "
                + customerKey + " AND cp.shop_id = " + shopId + "))";
    }

    /** Explicit unsupported-operation guard (kb/08 O7: refunds unresolved). */
    public void refund(long customerId, BigDecimal amount, String reason) {
        throw new ErrsException.State(
                "refunds/credits are not implemented: legacy behavior is an "
                + "unresolved research question (kb/08 O7). Refusing to invent "
                + "semantics. Request: " + reason);
    }
}

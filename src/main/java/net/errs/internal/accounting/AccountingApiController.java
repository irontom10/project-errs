package net.errs.internal.accounting;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.engine.ErrsException;
import net.errs.engine.ar.ArService;
import net.errs.internal.util.Boundary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Accounting (read views + AR payment posting).
 *  Financial mutations pass through the engine ArService only. */
@RestController
@RequestMapping("/api/v1/accounting")
public class AccountingApiController {

    private final AccountingService accounting;
    private final EngineHolder engines;

    public AccountingApiController(AccountingService accounting,
                                   EngineHolder engines) {
        this.accounting = accounting;
        this.engines = engines;
    }

    @GetMapping("/ar")
    public Map<String, Object> ar(@RequestParam(required = false)
                                  String q) {
        return Map.of("rows", accounting.arList(q));
    }

    @GetMapping("/ar/{customerId}")
    public Map<String, Object> arDetail(@PathVariable long customerId) {
        return accounting.arDetail(customerId);
    }

    /** Body: amount, method? (default CHECK), receivedAt? (date or
     *  datetime; default now), reference (required — check number or
     *  receipt number, unique per shop: the idempotency key),
     *  allocations[{invoiceId, amount}] (sum must equal amount). */
    @PostMapping("/ar/{customerId}/payments")
    public Map<String, Object> postPayment(@PathVariable long customerId,
                                           @RequestBody Map<String, Object> b) {
        String reference = Boundary.text(b.get("reference"));
        if (reference == null) {
            throw new ErrsException.Validation(
                    "payment reference required (check number or receipt"
                    + " number; unique per shop — idempotency key)");
        }
        // QA F4 (fx-probe-accounting-writes): customer_payments.amount
        // and customer_payment_allocations.amount are DECIMAL(19,2);
        // over-width used to surface as MySQL 1264 -> Invariant 500.
        BigDecimal amount = AccountingService.amount(b.get("amount"),
                "amount");
        String method = Boundary.text(b.get("method"));
        if (method == null) {
            method = "CHECK";
        }
        LocalDateTime receivedAt =
                Boundary.dateTime(b.get("receivedAt"), "receivedAt");
        if (receivedAt == null) {
            receivedAt = LocalDateTime.now();
        }
        List<ArService.Allocation> allocations = new ArrayList<>();
        Object alloc = b.get("allocations");
        if (alloc instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) {
                    throw new ErrsException.Validation(
                            "allocation must be an object");
                }
                allocations.add(new ArService.Allocation(
                        Boundary.id(m.get("invoiceId"),
                                "allocation invoiceId"),
                        AccountingService.amount(m.get("amount"),
                                "allocation amount")));
            }
        } else if (alloc != null) {
            throw new ErrsException.Validation(
                    "allocations must be an array");
        }
        engines.engine().ar().postPayment(customerId, amount, method,
                receivedAt, reference, allocations);
        return Map.of("posted", customerId);
    }

    @PostMapping("/ar/{customerId}/refund")
    public Map<String, Object> refund(@PathVariable long customerId,
                                      @RequestBody Map<String, String> b) {
        BigDecimal amount = Boundary.money(b.get("amount"), "amount");
        engines.engine().ar().refund(customerId, amount, b.get("reason"));
        return Map.of("refunded", customerId);
    }

    @GetMapping("/aging")
    public Map<String, Object> aging() {
        return Map.of("rows", accounting.aging());
    }

    @GetMapping("/gl")
    public Map<String, Object> gl(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Long accountId) {
        return Map.of("rows", accounting.glEntries(from, to, accountId));
    }

    @GetMapping("/gl/{entryId}")
    public Map<String, Object> glEntry(@PathVariable long entryId) {
        return accounting.glEntry(entryId);
    }

    /** Legacy GL Adjustments (frmGLzGLAdjustments): a balanced manual
     *  entry. Body: date (YYYY-MM-DD), reason, lines[{accountId,
     *  amount, debit (true=debit side), description?}]. Total debits
     *  must equal total credits (the engine enforces the balance). */
    @PostMapping("/adjustments")
    public Map<String, Object> postAdjustment(
            @RequestBody Map<String, Object> b) {
        java.time.LocalDate date = Boundary.date(b.get("date"), "date");
        String reason = Boundary.requiredText(b.get("reason"), "reason");
        List<AccountingService.AdjustmentLine> lines = new ArrayList<>();
        Object raw = b.get("lines");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new ErrsException.Validation("lines[] required");
        }
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw new ErrsException.Validation(
                        "adjustment line must be an object");
            }
            lines.add(new AccountingService.AdjustmentLine(
                    Boundary.id(m.get("accountId"), "line accountId"),
                    Boundary.money(m.get("amount"), "line amount"),
                    Boolean.TRUE.equals(m.get("debit")),
                    Boundary.text(m.get("description"))));
        }
        long id = accounting.postAdjustment(date, reason, lines);
        return Map.of("id", id);
    }

    /** Legacy period close (frmGLyGeneralLedgerCloseDialog): zeroes all
     *  posted revenue/expense activity in [from, to] into the equity
     *  account via one balanced gl_close entry. Body: from, to
     *  (YYYY-MM-DD), equityAccountId. Closing the same period twice is
     *  a 409 Duplicate (idempotency key CLOSE-<from>-<to>). */
    @PostMapping("/close")
    public Map<String, Object> closePeriod(
            @RequestBody Map<String, Object> b) {
        java.time.LocalDate from = Boundary.date(b.get("from"), "from");
        java.time.LocalDate to = Boundary.date(b.get("to"), "to");
        long equity = Boundary.id(b.get("equityAccountId"),
                "equityAccountId");
        long id = accounting.closePeriod(from, to, equity);
        return Map.of("id", id);
    }

    @GetMapping("/chart")
    public Map<String, Object> chart() {
        return Map.of("rows", accounting.chart());
    }

    /** Legacy Update Chart of Accounts dialog (corpus 16748+). */
    @PostMapping("/chart")
    public Map<String, Object> saveChart(@RequestBody Map<String, Object> b) {
        Long id = b.get("id") == null ? null
                : Boundary.id(b.get("id"), "id");
        Long parentId = b.get("parentId") == null ? null
                : Boundary.id(b.get("parentId"), "parentId");
        boolean active = !Boolean.FALSE.equals(b.get("active"));
        long saved = accounting.saveAccount(id,
                Boundary.text(b.get("code")), Boundary.text(b.get("name")),
                Boundary.text(b.get("type")), parentId, active);
        return Map.of("id", saved);
    }

    @GetMapping("/trial")
    public Map<String, Object> trial(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return Map.of("rows", accounting.trialBalance(from, to));
    }

    @GetMapping("/closing")
    public Map<String, Object> closing(@RequestParam String date) {
        return accounting.closing(Boundary.date(date, "date"));
    }

    @GetMapping("/statement/{customerId}")
    public Map<String, Object> statement(@PathVariable long customerId) {
        return accounting.statement(customerId);
    }
}
package net.errs.internal.accounting;

import java.util.List;
import java.util.Map;
import net.errs.common.engine.EngineHolder;
import net.errs.engine.ar.ArService;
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

    @PostMapping("/ar/{customerId}/payments")
    public Map<String, Object> postPayment(@PathVariable long customerId,
                                           @RequestBody Map<String, Object> b) {
        List<net.errs.engine.ar.ArService.Allocation> allocations = new java.util.ArrayList<>();
        Object alloc = b.get("allocations");
        if (alloc instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    allocations.add(new net.errs.engine.ar.ArService.Allocation(
                            Long.valueOf(String.valueOf(m.get("invoiceId"))),
                            new java.math.BigDecimal(
                                    String.valueOf(m.get("amount")))));
                }
            }
        }
        engines.engine().ar().postPayment(customerId,
                new java.math.BigDecimal(String.valueOf(b.get("amount"))),
                String.valueOf(b.getOrDefault("method", "CHECK")),
                b.get("receivedAt") == null
                        ? java.time.LocalDateTime.now()
                        : java.time.LocalDateTime.parse(
                                String.valueOf(b.get("receivedAt"))),
                b.get("reference") == null ? null
                        : String.valueOf(b.get("reference")),
                allocations);
        return Map.of("posted", customerId);
    }

    @PostMapping("/ar/{customerId}/refund")
    public Map<String, Object> refund(@PathVariable long customerId,
                                      @RequestBody Map<String, String> b) {
        engines.engine().ar().refund(customerId,
                new java.math.BigDecimal(b.get("amount")),
                b.get("reason"));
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

    @GetMapping("/chart")
    public Map<String, Object> chart() {
        return Map.of("rows", accounting.chart());
    }

    @GetMapping("/trial")
    public Map<String, Object> trial(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return Map.of("rows", accounting.trialBalance(from, to));
    }

    @GetMapping("/closing")
    public Map<String, Object> closing(@RequestParam String date) {
        return accounting.closing(java.time.LocalDate.parse(date));
    }

    @GetMapping("/statement/{customerId}")
    public Map<String, Object> statement(@PathVariable long customerId) {
        return accounting.statement(customerId);
    }
}
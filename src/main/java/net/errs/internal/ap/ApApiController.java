package net.errs.internal.ap;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST surface for Accounts Payable (CONVENTIONS §4). Bill posting and
 * payment allocation go through the engine: duplicate payment reference
 * returns 409 Duplicate (idempotent), over-allocation is rejected by the
 * engine ceiling.
 */
@RestController
@RequestMapping("/api/v1/ap")
public class ApApiController {

    private final ApModuleService ap;

    public ApApiController(ApModuleService ap) {
        this.ap = ap;
    }

    /** AP detail grid; status defaults to open (unpaid) bills. */
    @GetMapping("/bills")
    public Map<String, Object> bills(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        int capped = Math.min(Math.max(size, 1), 500);
        String filter = status == null || status.isBlank()
                ? "open" : status;
        return Map.of("rows", ap.bills(q, filter, page, capped),
                "page", page, "size", capped,
                "total", ap.count(q, filter));
    }

    @GetMapping("/bills/{id}")
    public Map<String, Object> bill(@PathVariable long id) {
        return ap.bill(id);
    }

    /** Body: vendorId, invoiceNumber?, billDate, dueDate?,
     *  purchaseOrderId?, lines[{partNumber?/partId?, description?,
     *  quantity, unitCost?}]. */
    @PostMapping("/bills")
    public ResponseEntity<Map<String, Object>> createBill(
            @RequestBody Map<String, Object> body) {
        long vendorId = toId(body.get("vendorId"), "vendorId");
        List<ApModuleService.BillLineInput> lines = new ArrayList<>();
        Object raw = body.get("lines");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) {
                    throw new ErrsException.Validation(
                            "line must be an object");
                }
                Map<String, Object> f = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getValue() != null) {
                        f.put(String.valueOf(e.getKey()), e.getValue());
                    }
                }
                lines.add(ap.lineFromJson(f));
            }
        }
        var result = ap.createBill(vendorId,
                str(body.get("invoiceNumber")),
                ap.date(str(body.get("billDate"))),
                ap.date(str(body.get("dueDate"))),
                body.get("purchaseOrderId") == null ? null
                        : toId(body.get("purchaseOrderId"),
                                "purchaseOrderId"),
                lines);
        return ResponseEntity.status(201).body(Map.of(
                "vendorBillId", result.vendorBillId(),
                "journalEntryId", result.journalEntryId(),
                "total", result.total()));
    }

    /** AP payment history grid. */
    @GetMapping("/payments")
    public Map<String, Object> payments(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        int capped = Math.min(Math.max(size, 1), 500);
        return Map.of("rows", ap.payments(q, page, capped),
                "page", page, "size", capped,
                "total", ap.countPayments(q));
    }

    /** Open (unpaid) bills of a vendor with remaining balances. */
    @GetMapping("/vendors/{vendorId}/open-bills")
    public Map<String, Object> openBills(@PathVariable long vendorId) {
        return Map.of("vendorId", vendorId,
                "bills", ap.openBills(vendorId));
    }

    /**
     * Body: vendorId, amount? (defaults to the sum of allocations),
     * method, paidAt (YYYY-MM-DD or datetime), reference (required,
     * unique per shop — replay returns 409),
     * allocations[{vendorBillId, amount? (defaults to bill remaining)}].
     */
    @PostMapping("/payments")
    public ResponseEntity<Map<String, Object>> pay(
            @RequestBody Map<String, Object> body) {
        List<ApModuleService.AllocationInput> allocations = new ArrayList<>();
        Object raw = body.get("allocations");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) {
                    throw new ErrsException.Validation(
                            "allocation must be an object");
                }
                Map<String, Object> f = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getValue() != null) {
                        f.put(String.valueOf(e.getKey()), e.getValue());
                    }
                }
                allocations.add(ap.allocationFromJson(f));
            }
        }
        var result = ap.pay(new ApModuleService.PaymentInput(
                toId(body.get("vendorId"), "vendorId"),
                body.get("amount") == null ? null
                        : new BigDecimal(
                                String.valueOf(body.get("amount"))),
                str(body.get("method")),
                ap.dateTime(str(body.get("paidAt"))),
                str(body.get("reference")),
                allocations));
        return ResponseEntity.status(201).body(Map.of(
                "vendorPaymentId", result.vendorPaymentId(),
                "journalEntryId", result.journalEntryId(),
                "amount", result.amount()));
    }

    private static long toId(Object v, String field) {
        if (v == null) {
            throw new ErrsException.Validation(field + " required");
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + v);
        }
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
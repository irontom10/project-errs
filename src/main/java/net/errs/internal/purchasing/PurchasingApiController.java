package net.errs.internal.purchasing;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST surface for Purchasing (CONVENTIONS §4). Receipt is idempotent per
 * line: replaying a fully-received line returns 409 Duplicate and writes
 * nothing.
 */
@RestController
@RequestMapping("/api/v1/purchasing")
public class PurchasingApiController {

    private final PurchasingService purchasing;

    public PurchasingApiController(PurchasingService purchasing) {
        this.purchasing = purchasing;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        int capped = Math.min(Math.max(size, 1), 500);
        return Map.of("rows", purchasing.list(q, status, page, capped),
                "page", page, "size", capped,
                "total", purchasing.count(q, status));
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable long id) {
        return purchasing.get(id);
    }

    /** Body: vendorId, poNumber?, expectedAt?, notes?, lines[]. */
    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody Map<String, Object> body) {
        Map<String, String> head = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : body.entrySet()) {
            if (e.getValue() != null
                    && !(e.getValue() instanceof List)) {
                head.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        List<Map<String, String>> lines = new ArrayList<>();
        Object raw = body.get("lines");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) {
                    throw new ErrsException.Validation(
                            "line must be an object");
                }
                Map<String, String> f = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getValue() != null) {
                        f.put(String.valueOf(e.getKey()),
                                String.valueOf(e.getValue()));
                    }
                }
                lines.add(f);
            }
        }
        long id = purchasing.create(head, lines);
        return ResponseEntity.status(201)
                .body(Map.of("purchaseOrderId", id));
    }

    /** Body: partNumber?/partId?, description?, quantity, unitCost? */
    @PostMapping("/{id}/lines")
    public ResponseEntity<Map<String, Object>> addLine(
            @PathVariable long id, @RequestBody Map<String, Object> body) {
        long lineId = purchasing.addLine(id, toStringMap(body));
        return ResponseEntity.status(201)
                .body(Map.of("purchaseOrderLineId", lineId));
    }

    @DeleteMapping("/{id}/lines/{lineId}")
    public Map<String, Object> deleteLine(@PathVariable long id,
                                          @PathVariable long lineId) {
        purchasing.deleteLine(id, lineId);
        return Map.of("deleted", lineId);
    }

    /**
     * Body: {"lineId": N, "quantity": Q} for one line, or {} (or
     * {"all": true}) to receive every remaining part line atomically.
     */
    @PostMapping("/{id}/receive")
    public Map<String, Object> receive(@PathVariable long id,
                                       @RequestBody(required = false)
                                       Map<String, Object> body) {
        Map<String, Object> b = body == null ? Map.of() : body;
        Long lineId = b.get("lineId") == null ? null
                : toId(b.get("lineId"), "lineId");
        BigDecimal qty = b.get("quantity") == null ? null
                : net.errs.internal.util.Boundary.money(
                        b.get("quantity"), "quantity");
        return purchasing.receive(id, lineId, qty);
    }

    /** Closes an open PO (terminal schema status 'cancelled'). */
    @PostMapping("/{id}/close")
    public Map<String, Object> close(@PathVariable long id) {
        purchasing.close(id);
        return Map.of("purchaseOrderId", id, "status", "cancelled");
    }

    private static Map<String, String> toStringMap(Map<String, Object> body) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : body.entrySet()) {
            if (e.getValue() != null) {
                out.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        return out;
    }

    private static Long toId(Object v, String field) {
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
}
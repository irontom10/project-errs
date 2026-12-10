package net.errs.internal.vendor;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Vendor Maintenance (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1/vendors")
public class VendorApiController {

    private final VendorService vendors;

    public VendorApiController(VendorService vendors) {
        this.vendors = vendors;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        int capped = Math.min(Math.max(size, 1), 500);
        return Map.of("rows", vendors.list(q, page, capped),
                "page", page, "size", capped,
                "total", vendors.count(q));
    }

    @GetMapping("/{id}")
    public VendorService.VendorRow get(@PathVariable long id) {
        return vendors.get(id);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody Map<String, String> body) {
        long id = vendors.create(body);
        return ResponseEntity.status(201).body(Map.of("vendorId", id));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable long id,
                                      @RequestBody Map<String, String> body) {
        vendors.update(id, body);
        return Map.of("vendorId", id);
    }

    /** Engine-derived open balance (bills minus payments/allocations). */
    @GetMapping("/{id}/balance")
    public Map<String, Object> balance(@PathVariable long id) {
        return Map.of("vendorId", id, "balance", vendors.balance(id));
    }

    @GetMapping("/{id}/bills")
    public Map<String, Object> bills(@PathVariable long id) {
        return Map.of("vendorId", id, "bills", vendors.bills(id));
    }

    @GetMapping("/{id}/payments")
    public Map<String, Object> payments(@PathVariable long id) {
        return Map.of("vendorId", id, "payments", vendors.payments(id));
    }

    /** Read-only vendor-part catalog (legacy tblPartsAltVendors parity). */
    @GetMapping("/{id}/parts")
    public Map<String, Object> catalog(@PathVariable long id) {
        return Map.of("vendorId", id, "parts", vendors.catalog(id));
    }
}
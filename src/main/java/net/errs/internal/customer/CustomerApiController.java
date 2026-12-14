package net.errs.internal.customer;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Customer Maintenance (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1/customers")
public class CustomerApiController {

    private final CustomerService customers;

    public CustomerApiController(CustomerService customers) {
        this.customers = customers;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        int capped = Math.min(Math.max(size, 1), 500);
        return Map.of("rows", customers.list(q, "id", page, capped),
                "page", page, "size", capped,
                "total", customers.count(q));
    }

    @GetMapping("/{id}")
    public CustomerService.CustomerRow get(@PathVariable long id) {
        return customers.get(id);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody Map<String, String> body) {
        long id = customers.create(body);
        return ResponseEntity.status(201)
                .body(Map.of("customerId", id));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable long id,
                                      @RequestBody Map<String, String> body) {
        customers.update(id, body);
        return Map.of("customerId", id);
    }

    @GetMapping("/{id}/contacts")
    public Object contacts(@PathVariable long id) {
        return customers.contacts(id);
    }

    @PostMapping("/{id}/contacts")
    public ResponseEntity<Map<String, Object>> addContact(
            @PathVariable long id, @RequestBody Map<String, String> body) {
        customers.addContact(id, body);
        return ResponseEntity.status(201).body(Map.of("customerId", id));
    }

    @DeleteMapping("/{id}/contacts/{contactId}")
    public Map<String, Object> deleteContact(@PathVariable long id,
                                             @PathVariable long contactId) {
        customers.deleteContact(id, contactId);
        return Map.of("deleted", contactId);
    }

    @GetMapping("/{id}/addresses")
    public Object addresses(@PathVariable long id) {
        return customers.addresses(id);
    }

    @PostMapping("/{id}/addresses")
    public ResponseEntity<Map<String, Object>> addAddress(
            @PathVariable long id, @RequestBody Map<String, String> body) {
        customers.addAddress(id, body);
        return ResponseEntity.status(201).body(Map.of("customerId", id));
    }

    @DeleteMapping("/{id}/addresses/{addressId}")
    public Map<String, Object> deleteAddress(@PathVariable long id,
                                             @PathVariable long addressId) {
        customers.deleteAddress(id, addressId);
        return Map.of("deleted", addressId);
    }
}
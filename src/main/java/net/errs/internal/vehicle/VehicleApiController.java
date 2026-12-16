package net.errs.internal.vehicle;

import java.util.Map;
import net.errs.internal.util.Boundary;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for vehicles (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1/vehicles")
public class VehicleApiController {

    private final VehicleService vehicles;

    public VehicleApiController(VehicleService vehicles) {
        this.vehicles = vehicles;
    }

    @GetMapping
    public Map<String, Object> search(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        int capped = Math.min(Math.max(size, 1), 500);
        return Map.of("rows", vehicles.search(q, page, capped),
                "page", page, "size", capped);
    }

    @GetMapping("/{id}")
    public VehicleService.VehicleRow get(@PathVariable long id) {
        return vehicles.get(id);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody Map<String, String> body) {
        long id = vehicles.create(body);
        return ResponseEntity.status(201).body(Map.of("vehicleId", id));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable long id,
                                      @RequestBody Map<String, String> body) {
        vehicles.update(id, body);
        return Map.of("vehicleId", id);
    }

    @GetMapping("/{id}/history")
    public Object history(@PathVariable long id) {
        return Map.of("links", vehicles.links(id),
                "serviceHistory", vehicles.serviceHistory(id),
                "reminders", vehicles.reminders(id));
    }

    @PostMapping("/{id}/links")
    public ResponseEntity<Map<String, Object>> addLink(
            @PathVariable long id, @RequestBody Map<String, String> body) {
        long customerId = Boundary.id(body.get("customerId"),
                "customerId");
        long linkId = vehicles.addLink(id, customerId,
                body.getOrDefault("kind", "owner"),
                body.get("from"), body.get("until"));
        return ResponseEntity.status(201).body(Map.of("linkId", linkId));
    }

    @PostMapping("/{id}/links/{linkId}/end")
    public Map<String, Object> endLink(@PathVariable long id,
                                       @PathVariable long linkId,
                                       @RequestBody Map<String, String> body) {
        vehicles.endLink(id, linkId, body.get("until"));
        return Map.of("linkId", linkId);
    }
}
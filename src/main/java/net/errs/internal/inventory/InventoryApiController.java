package net.errs.internal.inventory;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API for the Inventory module. */
@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryApiController {

    private final InventoryService inventory;

    public InventoryApiController(InventoryService inventory) {
        this.inventory = inventory;
    }

    public record AdjustRequest(Long partId, BigDecimal delta,
                                String reason) {}

    public record AdjustResponse(long partId, BigDecimal newOnHand) {}

    @GetMapping("/onhand")
    public InventoryService.Page<InventoryService.OnHandRow> onHand(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long locationId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return inventory.onHand(q, locationId, page, size);
    }

    @GetMapping("/low")
    public List<InventoryService.OnHandRow> low() {
        return inventory.lowStock();
    }

    @GetMapping("/value")
    public InventoryService.ValueSummary value() {
        return inventory.valuation();
    }

    @GetMapping("/movements")
    public InventoryService.Page<InventoryService.MovementRow> movements(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return inventory.movements(q, page, size);
    }

    @GetMapping("/backorder")
    public InventoryService.BackorderSummary backorder(
            @RequestParam java.util.Map<String, String> form) {
        return inventory.backorderPage(
                Integer.parseInt(form.getOrDefault("page", "1")),
                Integer.parseInt(form.getOrDefault("size", "50")),
                form);
    }

    @GetMapping("/worth")
    public InventoryService.WorthSummary worth(
            @RequestParam java.util.Map<String, String> form) {
        return inventory.worthPage(
                Integer.parseInt(form.getOrDefault("page", "1")),
                Integer.parseInt(form.getOrDefault("size", "50")),
                form);
    }

    @PostMapping("/adjustments")
    public AdjustResponse adjust(@RequestBody AdjustRequest req) {
        if (req.partId() == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "partId required");
        }
        BigDecimal newOnHand = inventory.adjust(req.partId(), req.delta(),
                req.reason());
        return new AdjustResponse(req.partId(), newOnHand);
    }
}
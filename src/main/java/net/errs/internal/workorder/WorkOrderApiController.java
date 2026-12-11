package net.errs.internal.workorder;

import java.util.Map;
import net.errs.common.engine.EngineHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Work Orders (CONVENTIONS §4). Financial mutations
 *  pass through the engine only. */
@RestController
@RequestMapping("/api/v1/workorders")
public class WorkOrderApiController {

    private final WorkOrderViewService view;
    private final EngineHolder engines;

    public WorkOrderApiController(WorkOrderViewService view,
                                  EngineHolder engines) {
        this.view = view;
        this.engines = engines;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(defaultValue = "open") String status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String paid) {
        return Map.of("rows", "closed".equals(status)
                ? view.closedList(q, from, to, paid, 500)
                : view.openList(q, 500));
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable long id) {
        return view.detail(id);
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, String> b) {
        long id = engines.engine().workOrders().createWo(
                b.getOrDefault("woNumber", view.nextWoNumber()),
                Long.parseLong(b.get("customerId")),
                b.get("assetId") == null ? null
                        : Long.valueOf(b.get("assetId")),
                b.get("employeeId") == null ? null
                        : Long.valueOf(b.get("employeeId")),
                b.get("taxRate") == null ? null
                        : new java.math.BigDecimal(b.get("taxRate")),
                Boolean.parseBoolean(b.get("taxExempt")),
                b.get("complaint"), null);
        return Map.of("workOrderId", id);
    }

    @PostMapping("/{id}/labor")
    public Map<String, Object> labor(@PathVariable long id,
                                     @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addLabor(id,
                b.get("description"),
                new java.math.BigDecimal(b.get("hours")),
                new java.math.BigDecimal(b.get("rate")),
                Boolean.parseBoolean(b.get("taxable")),
                b.get("laborCodeId") == null ? null
                        : Long.valueOf(b.get("laborCodeId")),
                b.get("employeeId") == null ? null
                        : Long.valueOf(b.get("employeeId")),
                Boolean.parseBoolean(b.get("warranty")));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/parts")
    public Map<String, Object> part(@PathVariable long id,
                                    @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addPart(id,
                b.get("partId") == null ? null : Long.valueOf(b.get("partId")),
                b.get("vendorId") == null ? null
                        : Long.valueOf(b.get("vendorId")),
                b.get("description"),
                new java.math.BigDecimal(b.get("quantity")),
                new java.math.BigDecimal(b.get("unitPrice")),
                b.get("unitCost") == null ? null
                        : new java.math.BigDecimal(b.get("unitCost")),
                null, null, null,
                Boolean.parseBoolean(b.get("taxable")),
                Boolean.parseBoolean(b.get("warranty")));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/sublets")
    public Map<String, Object> sublet(@PathVariable long id,
                                      @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addSublet(id,
                b.get("vendorId") == null ? null
                        : Long.valueOf(b.get("vendorId")),
                b.get("description"),
                new java.math.BigDecimal(b.get("salePrice")),
                new java.math.BigDecimal(b.get("cost")),
                Boolean.parseBoolean(b.get("taxable")));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/charges")
    public Map<String, Object> charge(@PathVariable long id,
                                      @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addCharge(id,
                b.get("kind"), b.get("description"),
                new java.math.BigDecimal(b.get("amount")),
                Boolean.parseBoolean(b.get("taxable")));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/complete")
    public Map<String, Object> complete(@PathVariable long id,
                                        @RequestBody Map<String, String> b) {
        var c = engines.engine().workOrders().complete(id,
                "13".equals(b.get("terms")),
                b.getOrDefault("method", "CASH"), b.get("terms"));
        return Map.of("invoiceId", c.invoiceId(),
                "journalEntryId", c.journalEntryId(),
                "total", c.totals().grandTotal());
    }

    @PostMapping("/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable long id,
                                      @RequestBody Map<String, String> b) {
        engines.engine().workOrders().reopen(id, b.get("reason"));
        return Map.of("reopened", id);
    }

    @PostMapping("/{id}/reclose")
    public Map<String, Object> reclose(@PathVariable long id,
                                       @RequestBody Map<String, String> b) {
        int seq = view.invoiceCount(id) + 1;
        var c = engines.engine().workOrders().reclose(id,
                "13".equals(b.get("terms")),
                b.getOrDefault("method", "CASH"), b.get("terms"), seq);
        return Map.of("invoiceId", c.invoiceId(),
                "journalEntryId", c.journalEntryId());
    }

    @PostMapping("/{id}/delete")
    public Map<String, Object> delete(@PathVariable long id,
                                      @RequestBody Map<String, String> b) {
        engines.engine().workOrders().deleteOpen(id, b.get("reason"));
        return Map.of("deleted", id);
    }

    @GetMapping("/{id}/invoice")
    public Map<String, Object> invoice(@PathVariable long id) {
        return view.invoice(id);
    }
}
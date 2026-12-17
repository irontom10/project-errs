package net.errs.internal.workorder;

import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.internal.util.Boundary;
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

    /** Live suggestions for the WO part picker datalist
     *  (WorkOrderViewService.partSearch: part number / description /
     *  alias with exact-match precedence — the round-8 PARITY-PARTS
     *  handoff fix). The server-rendered datalist only carries the
     *  baseline rows; typing queries this endpoint so an alias
     *  resolves to its part before submit. */
    @GetMapping("/part-search")
    public Map<String, Object> partSearch(
            @RequestParam(required = false) String q) {
        return Map.of("rows", view.partSearch(q, 50));
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, String> b) {
        long id = engines.engine().workOrders().createWo(
                b.getOrDefault("woNumber", view.nextWoNumber()),
                Boundary.id(b.get("customerId"), "customerId"),
                Boundary.idOrNull(b.get("assetId"), "assetId"),
                Boundary.idOrNull(b.get("employeeId"), "employeeId"),
                Boundary.moneyOrNull(b.get("taxRate"), "taxRate"),
                Boolean.parseBoolean(b.get("taxExempt")),
                b.get("complaint"), null);
        return Map.of("workOrderId", id);
    }

    @PostMapping("/{id}/labor")
    public Map<String, Object> labor(@PathVariable long id,
                                     @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addLabor(id,
                b.get("description"),
                Boundary.money(b.get("hours"), "hours"),
                Boundary.money(b.get("rate"), "rate"),
                Boolean.parseBoolean(b.get("taxable")),
                Boundary.idOrNull(b.get("laborCodeId"),
                        "laborCodeId"),
                Boundary.idOrNull(b.get("employeeId"), "employeeId"),
                Boolean.parseBoolean(b.get("warranty")));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/parts")
    public Map<String, Object> part(@PathVariable long id,
                                    @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addPart(id,
                Boundary.idOrNull(b.get("partId"), "partId"),
                Boundary.idOrNull(b.get("vendorId"), "vendorId"),
                b.get("description"),
                Boundary.money(b.get("quantity"), "quantity"),
                Boundary.money(b.get("unitPrice"), "unitPrice"),
                Boundary.moneyOrNull(b.get("unitCost"), "unitCost"),
                null, null, null,
                Boolean.parseBoolean(b.get("taxable")),
                Boolean.parseBoolean(b.get("warranty")));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/sublets")
    public Map<String, Object> sublet(@PathVariable long id,
                                      @RequestBody Map<String, String> b) {
        long line = engines.engine().workOrders().addSublet(id,
                Boundary.idOrNull(b.get("vendorId"), "vendorId"),
                b.get("description"),
                Boundary.money(b.get("salePrice"), "salePrice"),
                Boundary.money(b.get("cost"), "cost"),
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
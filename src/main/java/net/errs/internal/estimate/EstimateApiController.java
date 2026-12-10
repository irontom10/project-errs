package net.errs.internal.estimate;

import java.util.Map;
import net.errs.common.engine.EngineHolder;
import net.errs.engine.estimate.EstimateService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Quick Estimates (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1/estimates")
public class EstimateApiController {

    private final EstimateViewService view;
    private final EngineHolder engines;

    public EstimateApiController(EstimateViewService view,
                                 EngineHolder engines) {
        this.view = view;
        this.engines = engines;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) String q) {
        return Map.of("rows", view.list(q, 500));
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable long id) {
        return view.detail(id);
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, String> b) {
        long id = engines.engine().estimates().createEstimate(
                b.getOrDefault("estimateNumber",
                        view.nextEstimateNumber()),
                Long.parseLong(b.get("customerId")),
                b.get("assetId") == null ? null
                        : Long.valueOf(b.get("assetId")),
                b.get("problem"),
                b.get("validUntil") == null ? null
                        : java.time.LocalDate.parse(b.get("validUntil")));
        return Map.of("estimateId", id);
    }

    @PostMapping("/{id}/lines")
    public Map<String, Object> addLine(@PathVariable long id,
                                       @RequestBody Map<String, String> b) {
        long line = engines.engine().estimates().addLine(id,
                new EstimateService.Line(b.get("kind"),
                        b.get("partId") == null ? null
                                : Long.valueOf(b.get("partId")),
                        b.get("laborCodeId") == null ? null
                                : Long.valueOf(b.get("laborCodeId")),
                        b.get("description"),
                        new java.math.BigDecimal(b.get("quantity")),
                        new java.math.BigDecimal(b.get("unitPrice")),
                        Boolean.parseBoolean(b.get("taxable"))));
        return Map.of("lineId", line);
    }

    @PostMapping("/{id}/convert")
    public Map<String, Object> convert(@PathVariable long id,
                                       @RequestBody Map<String, String> b) {
        long woId = engines.engine().estimates().convertToWo(id,
                b.getOrDefault("woNumber", "ESTCONV-" + id),
                b.get("employeeId") == null ? null
                        : Long.valueOf(b.get("employeeId")),
                b.get("taxRate") == null ? null
                        : new java.math.BigDecimal(b.get("taxRate")));
        return Map.of("workOrderId", woId);
    }
}
package net.errs.internal.canned;

import java.util.Map;
import net.errs.internal.util.Boundary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST surface for Canned Jobs (CONVENTIONS §4). */
@RestController
@RequestMapping("/api/v1/canned")
public class CannedJobsApiController {

    private final CannedJobsService canned;

    public CannedJobsApiController(CannedJobsService canned) {
        this.canned = canned;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) String q) {
        return Map.of("rows", canned.list(q, 500));
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable long id) {
        return canned.detail(id);
    }

    @PostMapping
    public Map<String, Object> save(
            @RequestBody Map<String, String> b) {
        long id = canned.saveCannedJob(b);
        return Map.of("cannedJobId", id);
    }

    @PostMapping("/{id}/lines")
    public Map<String, Object> addLine(@PathVariable long id,
                                       @RequestBody Map<String, String> b) {
        long lineId = canned.addLine(id, b);
        return Map.of("lineId", lineId);
    }

    @PostMapping("/{id}/copy-to-wo")
    public Map<String, Object> copyToWo(@PathVariable long id,
                                        @RequestBody Map<String, String> b) {
        canned.copyToWorkOrder(id, Boundary.id(b.get("woId"), "woId"));
        return Map.of("copied", id);
    }
}
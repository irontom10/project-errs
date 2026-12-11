package net.errs.internal.labor;

import java.math.BigDecimal;
import java.util.List;
import net.errs.engine.ErrsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API for the Labor module. */
@RestController
@RequestMapping("/api/v1/labor")
public class LaborApiController {

    private final LaborService labor;

    public LaborApiController(LaborService labor) {
        this.labor = labor;
    }

    public record IdResponse(long id) {}

    public record OkResponse(boolean ok) {}

    public record PriceRequest(Long laborCodeId, String levelCode,
                               BigDecimal hourlyRate) {}

    @GetMapping("/codes")
    public LaborService.Page<LaborService.CodeRow> codes(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String track,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return labor.codes(q, null, track, page, size);
    }

    @PostMapping("/codes")
    public IdResponse createCode(@RequestBody LaborService.CodeRequest req) {
        return new IdResponse(labor.createCode(req));
    }

    @PutMapping("/codes/{id:\\d+}")
    public OkResponse updateCode(@PathVariable long id,
                                 @RequestBody LaborService.CodeRequest req) {
        labor.updateCode(id, req);
        return new OkResponse(true);
    }

    @GetMapping("/prices")
    public List<LaborService.PriceRow> prices(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return labor.prices(q, page, size);
    }

    /** Idempotent upsert of one (labor code, price level) rate. */
    @PostMapping("/prices")
    public OkResponse putPrice(@RequestBody PriceRequest req) {
        if (req.laborCodeId() == null) {
            throw new ErrsException.Validation("laborCodeId required");
        }
        labor.putPrice(req.laborCodeId(), req.levelCode(), req.hourlyRate());
        return new OkResponse(true);
    }

    /** Read-only employee rate overview (no engine mutation exists). */
    @GetMapping("/employees")
    public List<LaborService.EmployeeRow> employees() {
        return labor.employees();
    }
}
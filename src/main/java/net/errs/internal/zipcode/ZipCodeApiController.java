package net.errs.internal.zipcode;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API for the zip-code lookup (legacy frmZipCodesSub autofill). */
@RestController
@RequestMapping("/api/v1/zip-codes")
public class ZipCodeApiController {

    private final ZipCodeService zips;

    public ZipCodeApiController(ZipCodeService zips) {
        this.zips = zips;
    }

    @GetMapping
    public List<ZipCodeService.ZipRow> list(
            @RequestParam(required = false) String q) {
        return zips.list(q);
    }

    /** Legacy city/state autofill: exact zip match. */
    @GetMapping("/lookup/{zip}")
    public ZipCodeService.ZipRow lookup(@PathVariable String zip) {
        return zips.lookup(zip);
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, String> b) {
        long id = zips.create(b.get("zip"), b.get("city"),
                b.get("state"), b.get("stateName"));
        return Map.of("zipCodeId", id);
    }

    @PostMapping("/{id}/update")
    public Map<String, Object> update(@PathVariable long id,
                                      @RequestBody Map<String, String> b) {
        zips.update(id, b.get("city"), b.get("state"), b.get("stateName"));
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/delete")
    public Map<String, Object> delete(@PathVariable long id) {
        zips.delete(id);
        return Map.of("ok", true);
    }
}
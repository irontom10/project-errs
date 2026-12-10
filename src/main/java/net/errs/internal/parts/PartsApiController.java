package net.errs.internal.parts;

import java.math.BigDecimal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API for parts master data. Lists accept ?q=&page=&size= (size
 * capped at 500); mutations accept/return JSON; duplicate part numbers
 * surface as 409 through the shared error contract.
 */
@RestController
@RequestMapping("/api/v1/parts")
public class PartsApiController {

    private final PartService parts;

    public PartsApiController(PartService parts) {
        this.parts = parts;
    }

    public record IdResponse(long id) {}

    public record AliasRequest(String alternateNumber, String aliasKind) {}

    public record VendorPartRequest(Long vendorId, String vendorPartNumber,
                                    BigDecimal lastUnitCost) {}

    public record KitComponentRequest(Long componentPartId,
                                      BigDecimal quantity) {}

    public record PriceRequest(String levelCode, BigDecimal unitPrice) {}

    public record CategoryRequest(String code, String name) {}

    public record OkResponse(boolean ok) {}

    @GetMapping
    public PartService.Page<PartService.PartRow> list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return parts.list(q, page, size);
    }

    @GetMapping("/{id:\\d+}")
    public PartService.PartDetail detail(@PathVariable long id) {
        return parts.get(id);
    }

    @PostMapping
    public IdResponse create(@RequestBody PartService.PartRequest req) {
        return new IdResponse(parts.create(req));
    }

    @PutMapping("/{id:\\d+}")
    public OkResponse update(@PathVariable long id,
                             @RequestBody PartService.PartRequest req) {
        parts.update(id, req);
        return new OkResponse(true);
    }

    @PutMapping("/{id:\\d+}/prices")
    public OkResponse setPrice(@PathVariable long id,
                               @RequestBody PriceRequest req) {
        parts.setPrice(id, req.levelCode(), req.unitPrice());
        return new OkResponse(true);
    }

    @GetMapping("/{id:\\d+}/aliases")
    public java.util.List<PartService.AliasRow> aliases(
            @PathVariable long id) {
        return parts.get(id).aliases();
    }

    @PostMapping("/{id:\\d+}/aliases")
    public IdResponse addAlias(@PathVariable long id,
                               @RequestBody AliasRequest req) {
        return new IdResponse(parts.addAlias(id, req.alternateNumber(),
                req.aliasKind()));
    }

    @DeleteMapping("/{id:\\d+}/aliases/{aliasId:\\d+}")
    public OkResponse removeAlias(@PathVariable long id,
                                  @PathVariable long aliasId) {
        parts.removeAlias(id, aliasId);
        return new OkResponse(true);
    }

    @GetMapping("/{id:\\d+}/vendor-parts")
    public java.util.List<PartService.VendorPartRow> vendorParts(
            @PathVariable long id) {
        return parts.get(id).vendorParts();
    }

    @PostMapping("/{id:\\d+}/vendor-parts")
    public IdResponse addVendorPart(@PathVariable long id,
                                    @RequestBody VendorPartRequest req) {
        if (req.vendorId() == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "vendorId required");
        }
        return new IdResponse(parts.addVendorPart(id, req.vendorId(),
                req.vendorPartNumber(), req.lastUnitCost()));
    }

    @DeleteMapping("/{id:\\d+}/vendor-parts/{vendorPartId:\\d+}")
    public OkResponse removeVendorPart(@PathVariable long id,
                                       @PathVariable long vendorPartId) {
        parts.removeVendorPart(id, vendorPartId);
        return new OkResponse(true);
    }

    @GetMapping("/{id:\\d+}/kit-components")
    public java.util.List<PartService.KitRow> kitComponents(
            @PathVariable long id) {
        return parts.get(id).kitComponents();
    }

    @PostMapping("/{id:\\d+}/kit-components")
    public OkResponse addKitComponent(@PathVariable long id,
                                      @RequestBody KitComponentRequest req) {
        if (req.componentPartId() == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "componentPartId required");
        }
        parts.addKitComponent(id, req.componentPartId(), req.quantity());
        return new OkResponse(true);
    }

    @DeleteMapping("/{id:\\d+}/kit-components/{componentPartId:\\d+}")
    public OkResponse removeKitComponent(
            @PathVariable long id, @PathVariable long componentPartId) {
        parts.removeKitComponent(id, componentPartId);
        return new OkResponse(true);
    }

    @GetMapping("/categories")
    public java.util.List<PartService.CategoryRow> categories() {
        return parts.categories();
    }

    @PostMapping("/categories")
    public IdResponse addCategory(@RequestBody CategoryRequest req) {
        return new IdResponse(parts.addCategory(req.code(), req.name()));
    }

    @GetMapping("/price-levels")
    public java.util.List<PartService.LevelRow> priceLevels() {
        return parts.priceLevels();
    }
}
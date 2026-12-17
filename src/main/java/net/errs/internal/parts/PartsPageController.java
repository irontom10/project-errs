package net.errs.internal.parts;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Thymeleaf page routes for the Parts module (legacy Parts Maintenance).
 * Form posts land here and redirect; business errors surface through the
 * shared error window via GlobalExceptionHandler.
 */
@Controller
public class PartsPageController {

    private final PartService parts;
    private final PartUsageService usage;
    private final PartGroupService groups;
    private final NavRegistry nav;
    private final ShopContext shop;

    public PartsPageController(PartService parts, PartUsageService usage,
                               PartGroupService groups,
                               NavRegistry nav, ShopContext shop) {
        this.parts = parts;
        this.usage = usage;
        this.groups = groups;
        this.nav = nav;
        this.shop = shop;
    }

    /** Legacy Part Search window (vm/shots/partsearch.png): the field
     * grid filters server-side; q remains as a generic fallback used by
     * the E2E suites. */
    @GetMapping("/parts")
    public String list(@RequestParam java.util.Map<String, String> form,
                       Model model) {
        shell(model);
        boolean beginsWith = "on".equals(form.get("beginsWith"));
        int page = pageNumber(form.get("page"), 1);
        int size = pageNumber(form.get("size"), 50);
        var result = parts.searchPage(form, beginsWith, page, size);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("groups", groups.list(""));
        model.addAttribute("levels", parts.priceLevels());
        var columns = parts.searchColumns();
        model.addAttribute("columns", columns);
        model.addAttribute("sort", net.errs.common.web.ListGrid.sort(form, columns, "partNumber"));
        model.addAttribute("form", form);
        model.addAttribute("beginsWith", beginsWith);
        // WO context (legacy Find Part from the WO parts window):
        // each row gains an Add-to-WO action when ?wo= is set.
        model.addAttribute("wo",
                form.get("wo") == null || form.get("wo").isBlank()
                        ? null : form.get("wo").trim());
        return "internal/pages/parts/list";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
        }
    }

    @GetMapping("/parts/new")
    public String newForm(
            @RequestParam(required = false) String number, Model model) {
        shell(model);
        model.addAttribute("part", null);
        // Quick Add &Setup (kb/07): the PO datasheet hands the
        // not-found part number over so the full form opens prefilled.
        model.addAttribute("prefillNumber",
                number == null ? "" : number.trim());
        model.addAttribute("priceValues", Map.of());
        model.addAttribute("levels", parts.priceLevels());
        model.addAttribute("categories", parts.categories());
        return "internal/pages/parts/form";
    }

    @PostMapping("/parts/new")
    public String create(@RequestParam String partNumber,
                         @RequestParam String description,
                         @RequestParam(required = false) Long categoryId,
                         @RequestParam(required = false) String stockItem,
                         @RequestParam(required = false) String minimumQuantity,
                         @RequestParam(required = false) String reorderQuantity,
                         @RequestParam java.util.Map<String, String> all) {
        long id = parts.create(request(partNumber, description, categoryId,
                stockItem, minimumQuantity, reorderQuantity, all));
        return "redirect:/parts/" + id;
    }

    @GetMapping("/parts/{id}")
    public String detail(@PathVariable long id,
                         @RequestParam(defaultValue = "") String componentSearch,
                         Model model) {
        shell(model);
        model.addAttribute("part", parts.get(id));
        model.addAttribute("usageLines", usage.forPart(id));
        model.addAttribute("levels", parts.priceLevels());
        model.addAttribute("vendors", parts.vendorOptions());
        model.addAttribute("componentSearch", componentSearch.trim());
        model.addAttribute("partOptions", parts.componentOptions(id, componentSearch.trim()));
        return "internal/pages/parts/detail";
    }

    @GetMapping("/parts/{id}/edit")
    public String editForm(@PathVariable long id, Model model) {
        shell(model);
        PartService.PartDetail detail = parts.get(id);
        model.addAttribute("part", detail);
        model.addAttribute("priceValues", priceValues(detail));
        model.addAttribute("levels", parts.priceLevels());
        model.addAttribute("categories", parts.categories());
        return "internal/pages/parts/form";
    }

    @PostMapping("/parts/{id}/edit")
    public String update(@PathVariable long id,
                         @RequestParam String partNumber,
                         @RequestParam String description,
                         @RequestParam(required = false) Long categoryId,
                         @RequestParam(required = false) String stockItem,
                         @RequestParam(required = false) String minimumQuantity,
                         @RequestParam(required = false) String reorderQuantity,
                         @RequestParam java.util.Map<String, String> all) {
        parts.update(id, request(partNumber, description, categoryId,
                stockItem, minimumQuantity, reorderQuantity, all));
        return "redirect:/parts/" + id;
    }

    @PostMapping("/parts/{id}/aliases")
    public String addAlias(@PathVariable long id,
                           @RequestParam String alternateNumber,
                           @RequestParam(required = false) String aliasKind) {
        parts.addAlias(id, alternateNumber, aliasKind);
        return "redirect:/parts/" + id;
    }

    @PostMapping("/parts/{id}/aliases/remove")
    public String removeAlias(@PathVariable long id,
                              @RequestParam long aliasId) {
        parts.removeAlias(id, aliasId);
        return "redirect:/parts/" + id;
    }

    @PostMapping("/parts/{id}/vendor-parts")
    public String addVendorPart(@PathVariable long id,
                                @RequestParam long vendorId,
                                @RequestParam String vendorPartNumber,
                                @RequestParam(required = false)
                                String lastUnitCost) {
        parts.addVendorPart(id, vendorId, vendorPartNumber, dec(lastUnitCost));
        return "redirect:/parts/" + id;
    }

    @PostMapping("/parts/{id}/vendor-parts/remove")
    public String removeVendorPart(@PathVariable long id,
                                   @RequestParam long vendorPartId) {
        parts.removeVendorPart(id, vendorPartId);
        return "redirect:/parts/" + id;
    }

    @PostMapping("/parts/{id}/kit-components")
    public String addKitComponent(@PathVariable long id,
                                  @RequestParam long componentPartId,
                                  @RequestParam String quantity) {
        parts.addKitComponent(id, componentPartId, dec(quantity));
        return "redirect:/parts/" + id + "#kit-components";
    }

    @PostMapping("/parts/{id}/kit-components/remove")
    public String removeKitComponent(@PathVariable long id,
                                     @RequestParam long componentPartId) {
        parts.removeKitComponent(id, componentPartId);
        return "redirect:/parts/" + id + "#kit-components";
    }

    @PostMapping("/parts/{id}/prices")
    public String setPrice(@PathVariable long id,
                           @RequestParam String levelCode,
                           @RequestParam String unitPrice) {
        parts.setPrice(id, levelCode, dec(unitPrice));
        return "redirect:/parts/" + id;
    }

    @GetMapping("/parts/categories")
    public String categories(@RequestParam java.util.Map<String, String> form,
                             Model model) {
        shell(model);
        var columns = PartService.categoryColumns();
        var result = parts.categoryPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "name"));
        model.addAttribute("form", form);
        return "internal/pages/parts/categories";
    }

    @PostMapping("/parts/categories")
    public String addCategory(@RequestParam(required = false) String code,
                              @RequestParam String name) {
        parts.addCategory(code, name);
        return "redirect:/parts/categories";
    }

    // ---- helpers ----

    private PartService.PartRequest request(String partNumber,
                                            String description,
                                            Long categoryId,
                                            String stockItem,
                                            String minimumQuantity,
                                            String reorderQuantity,
                                            java.util.Map<String, String> all) {
        java.util.Map<String, BigDecimal> prices = new java.util.LinkedHashMap<>();
        List<PartService.LevelRow> levels = parts.priceLevels();
        for (PartService.LevelRow level : levels) {
            String v = all.get("price." + level.code());
            if (v != null && !v.isBlank()) {
                prices.put(level.code(), dec(v));
            }
        }
        return new PartService.PartRequest(partNumber, description,
                categoryId, stockItem != null, dec(minimumQuantity),
                dec(reorderQuantity), prices);
    }

    /** Stored prices per level code for form prefill (no recompute). */
    private java.util.Map<String, String> priceValues(
            PartService.PartDetail detail) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (PartService.PriceRow row : detail.prices()) {
            if (row.unitPrice() != null) {
                out.put(row.levelCode(), row.unitPrice().toPlainString());
            }
        }
        return out;
    }

    private static BigDecimal dec(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(v.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("invalid number: " + v);
        }
    }

    // ---- ABCD bulk price update (legacy frmPartsUpdateABCD) ----

    @GetMapping("/parts/price-update")
    public String priceUpdate(@RequestParam(required = false) Long vendor,
                              @RequestParam(required = false) String group,
                              Model model) {
        shell(model);
        var missing = parts.missingPriceLevels();
        model.addAttribute("missingLevels", missing);
        model.addAttribute("rows", missing.isEmpty() ? parts.abcdRows(vendor, group) : List.of());
        model.addAttribute("vendors", parts.vendorOptions());
        model.addAttribute("groups", groups.list(null));
        model.addAttribute("vendor", vendor == null ? "" : vendor);
        model.addAttribute("group", group == null ? "" : group);
        model.addAttribute("title", "Parts Price Update");
        return "internal/pages/parts/price-update";
    }

    @PostMapping("/parts/price-update/setup")
    public String setupPriceLevels() {
        parts.setupPriceLevels();
        return "redirect:/parts/price-update";
    }

    @PostMapping("/parts/price-update")
    public String runPriceUpdate(
            @RequestParam Map<String, String> form,
            @RequestParam(name = "partIds", required = false)
                    List<Long> partIds,
            org.springframework.web.servlet.mvc.support.RedirectAttributes ra) {
        // legacy guards (corpus): per-tier "You must first enter a
        // percent increase for PriceX."
        BigDecimal[] percents = new BigDecimal[4];
        String[] codes = {"A", "B", "C", "D"};
        for (int i = 0; i < codes.length; i++) {
            String s = form.get("percent" + codes[i]);
            if (s == null || s.trim().isEmpty()) {
                throw new ErrsException.Validation(
                        "You must first enter a percent increase for Price"
                        + codes[i] + ".");
            }
            try {
                percents[i] = new BigDecimal(s.trim());
            } catch (NumberFormatException e) {
                throw new ErrsException.Validation(
                        "percent for Price" + codes[i] + " must be numeric");
            }
        }
        int n = parts.bulkPriceUpdate(partIds, percents);
        ra.addFlashAttribute("updated", n);
        if (form.get("vendor") != null && !form.get("vendor").isBlank()) {
            ra.addAttribute("vendor", form.get("vendor"));
        }
        if (form.get("group") != null && !form.get("group").isBlank()) {
            ra.addAttribute("group", form.get("group"));
        }
        return "redirect:/parts/price-update";
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }

}
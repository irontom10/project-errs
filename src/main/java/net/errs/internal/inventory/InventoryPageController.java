package net.errs.internal.inventory;

import java.math.BigDecimal;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Thymeleaf page routes for the Inventory module. */
@Controller
public class InventoryPageController {

    private final InventoryService inventory;
    private final NavRegistry nav;
    private final ShopContext shop;
    private final net.errs.internal.parts.PartService parts;

    public InventoryPageController(InventoryService inventory,
                                   NavRegistry nav, ShopContext shop,
                                   net.errs.internal.parts.PartService parts) {
        this.inventory = inventory;
        this.nav = nav;
        this.shop = shop;
        this.parts = parts;
    }

    @GetMapping("/inventory")
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(required = false) Long locationId,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       @RequestParam(defaultValue = "false") boolean showValue,
                       @RequestParam java.util.Map<String,String> form,
                       Model model) {
        shell(model);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("locationId", locationId);
        model.addAttribute("locations", inventory.locations());
        var result = inventory.onHand(q, locationId, page, size, form);
        var columns = InventoryService.listColumns();
        model.addAttribute("rows", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort", net.errs.common.web.ListGrid.sort(form, columns, "partNumber"));
        model.addAttribute("form", form);
        if (showValue) {
            model.addAttribute("value", inventory.valuationTotal());
        }
        model.addAttribute("policy", inventory.negativePolicy());
        return "internal/pages/inventory/list";
    }

    @GetMapping("/inventory/low")
    public String low(@RequestParam java.util.Map<String, String> form,
                      Model model) {
        shell(model);
        var columns = InventoryService.lowColumns();
        var result = inventory.lowPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns, "partNumber"));
        model.addAttribute("form", form);
        return "internal/pages/inventory/low";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("Invalid page or page size");
        }
    }

    /** Legacy "Receive Ordered Inventory" (frmInventoryListOnOrder):
     *  stock parts at/over the reorder point (kb/07 live-verified). */
    @GetMapping("/inventory/on-order")
    public String onOrder(@RequestParam java.util.Map<String, String> form,
                          Model model) {
        shell(model);
        var columns = InventoryService.onOrderColumns();
        var result = inventory.onOrderPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns,
                        "partNumber"));
        model.addAttribute("form", form);
        return "internal/pages/inventory/on-order";
    }

    /** Legacy frmInventoryPartsBackorder — "Parts Currently On Order"
     *  (corpus evidence): stock parts at the reorder point, part-level
     *  rows with vendor + letter-range filters and a Total Cost grand
     *  total. */
    @GetMapping("/inventory/backorder")
    public String backorder(@RequestParam java.util.Map<String, String> form,
                            Model model) {
        shell(model);
        var columns = InventoryService.backorderColumns();
        var result = inventory.backorderPage(
                pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.page().items());
        model.addAttribute("pagination", result.page());
        model.addAttribute("totalCost", result.totalCost());
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns,
                        "partNumber"));
        model.addAttribute("form", form);
        model.addAttribute("vendors", inventory.backorderVendors());
        return "internal/pages/inventory/backorder";
    }

    /** Legacy frmInventoryWorth — "Current Inventory Worth" (corpus
     *  evidence): stock parts with non-zero on hand; Wholesale /
     *  Retail / Net footer totals. */
    @GetMapping("/inventory/worth")
    public String worth(@RequestParam java.util.Map<String, String> form,
                        Model model) {
        shell(model);
        var columns = InventoryService.worthColumns();
        var result = inventory.worthPage(pageNumber(form.get("page"), 1),
                pageNumber(form.get("size"), 50), form);
        model.addAttribute("rows", result.page().items());
        model.addAttribute("pagination", result.page());
        model.addAttribute("wholesaleTotal", result.wholesaleTotal());
        model.addAttribute("retailTotal", result.retailTotal());
        model.addAttribute("netTotal", result.netTotal());
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns,
                        "partNumber"));
        model.addAttribute("form", form);
        return "internal/pages/inventory/worth";
    }

    @GetMapping("/inventory/history")
    public String history(@RequestParam java.util.Map<String, String> form,
                          Model model) {
        shell(model);
        var columns = InventoryService.historyColumns();
        // Ledger pages open newest-first; an explicit sort wins.
        var f = new java.util.LinkedHashMap<>(form);
        f.putIfAbsent("order", "occurredAt:desc");
        var result = inventory.historyPage(pageNumber(f.get("page"), 1),
                pageNumber(f.get("size"), 50), f);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(f, columns, "occurredAt"));
        model.addAttribute("form", f);
        model.addAttribute("q", f.getOrDefault("q", ""));
        return "internal/pages/inventory/history";
    }

    @GetMapping("/inventory/adjust")
    public String adjustForm(@RequestParam(required = false) Long partId,
                             @RequestParam(defaultValue = "") String q,
                             Model model) {
        shell(model);
        model.addAttribute("q", q.trim());
        model.addAttribute("stockParts", parts.stockOptions(partId, q.trim()));
        model.addAttribute("preselect", partId);
        model.addAttribute("policy", inventory.negativePolicy());
        return "internal/pages/inventory/adjust";
    }

    @PostMapping("/inventory/adjust")
    public String adjust(@RequestParam long partId,
                         @RequestParam String delta,
                         @RequestParam(required = false) String reason) {
        BigDecimal d;
        try {
            d = new BigDecimal(delta.trim());
        } catch (NumberFormatException | NullPointerException e) {
            throw new ErrsException.Validation(
                    "adjustment quantity must be a number");
        }
        inventory.adjust(partId, d, reason);
        return "redirect:/inventory";
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }
}
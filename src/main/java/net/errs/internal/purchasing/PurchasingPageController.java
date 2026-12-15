package net.errs.internal.purchasing;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.internal.vendor.VendorService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Purchasing pages (legacy Vendors menu): PO grids by open/received/closed
 * bucket, PO create with part or free-description lines, line receipt
 * through the engine inventory ledger, atomic receive-all and close.
 */
@Controller
public class PurchasingPageController {

    private final PurchasingService purchasing;
    private final VendorService vendors;
    private final net.errs.internal.parts.PartService parts;

    public PurchasingPageController(PurchasingService purchasing,
                                    VendorService vendors,
                                    net.errs.internal.parts.PartService parts) {
        this.purchasing = purchasing;
        this.vendors = vendors;
        this.parts = parts;
    }

    @GetMapping("/purchasing")
    public String list(@RequestParam Map<String, String> form,
                       Model model) {
        var columns = PurchasingService.listColumns();
        // PO lists open newest-first (legacy ordered by id DESC);
        // an explicit sort wins.
        var f = new LinkedHashMap<>(form);
        f.putIfAbsent("order", "number:desc");
        var result = purchasing.gridPage(f.get("status"),
                pageNumber(f.get("page"), 1),
                pageNumber(f.get("size"), 50), f);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(f, columns, "number"));
        model.addAttribute("form", f);
        model.addAttribute("title", "Purchase Orders");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/purchasing/list";
    }

    private static int pageNumber(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new net.errs.engine.ErrsException.Validation(
                    "Invalid page or page size");
        }
    }

    @GetMapping("/purchasing/new")
    public String formNew(Model model) {
        model.addAttribute("vendors", vendors.pick(500));
        model.addAttribute("nextNumber", purchasing.nextPoNumber());
        model.addAttribute("today",
                java.time.LocalDate.now().toString());
        model.addAttribute("partOptions", parts.partOptions());
        model.addAttribute("title", "New Purchase Order");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/purchasing/form";
    }

    @PostMapping("/purchasing")
    public String create(@RequestParam Map<String, String> head,
                         @RequestParam(required = false)
                         List<String> linePartNumber,
                         @RequestParam(required = false)
                         List<String> lineDescription,
                         @RequestParam(required = false)
                         List<String> lineQuantity,
                         @RequestParam(required = false)
                         List<String> lineUnitCost) {
        long id = purchasing.create(head,
                lineForms(linePartNumber, lineDescription, lineQuantity,
                        lineUnitCost));
        return "redirect:/purchasing/" + id;
    }

    @GetMapping("/purchasing/{id}")
    public String detail(@PathVariable long id, Model model) {
        model.addAttribute("po", purchasing.get(id));
        model.addAttribute("title", "Purchase Order " + id);
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/purchasing/detail";
    }

    @PostMapping("/purchasing/{id}/calculate")
    public String calculate(@PathVariable long id) {
        purchasing.recalculate(id);
        return "redirect:/purchasing/" + id;
    }

    @PostMapping("/purchasing/{id}/notes")
    public String notes(@PathVariable long id,
                        @RequestParam java.util.Map<String, String> form) {
        purchasing.updateNotes(id, form.get("notes"),
                form.get("expectedAt"));
        return "redirect:/purchasing/" + id;
    }

    @PostMapping("/purchasing/{id}/lines")
    public String addLine(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        purchasing.addLine(id, form);
        return "redirect:/purchasing/" + id;
    }

    @PostMapping("/purchasing/{id}/lines/{lineId}/delete")
    public String deleteLine(@PathVariable long id,
                             @PathVariable long lineId) {
        purchasing.deleteLine(id, lineId);
        return "redirect:/purchasing/" + id;
    }

    /** Receives one line (lineId + quantity) or all remaining lines. */
    @PostMapping("/purchasing/{id}/receive")
    public String receive(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        Long lineId = blankId(form.get("lineId"));
        BigDecimal qty = null;
        String q = form.get("quantity");
        if (q != null && !q.isBlank()) {
            try {
                qty = new BigDecimal(q.trim());
            } catch (NumberFormatException e) {
                throw new net.errs.engine.ErrsException.Validation(
                        "quantity must be numeric: " + q);
            }
        }
        purchasing.receive(id, lineId, qty);
        return "redirect:/purchasing/" + id;
    }

    @PostMapping("/purchasing/{id}/close")
    public String close(@PathVariable long id) {
        purchasing.close(id);
        return "redirect:/purchasing/" + id;
    }

    private static List<Map<String, String>> lineForms(
            List<String> partNumber, List<String> description,
            List<String> quantity, List<String> cost) {
        List<Map<String, String>> out = new ArrayList<>();
        if (partNumber == null) {
            return out;
        }
        for (int i = 0; i < partNumber.size(); i++) {
            String pn = at(partNumber, i);
            String desc = at(description, i);
            String qty = at(quantity, i);
            String cst = at(cost, i);
            if (isBlank(pn) && isBlank(desc) && isBlank(qty)
                    && isBlank(cst)) {
                continue; // empty grid row
            }
            Map<String, String> f = new LinkedHashMap<>();
            f.put("partNumber", pn);
            f.put("description", desc);
            f.put("quantity", qty);
            f.put("unitCost", cst);
            out.add(f);
        }
        return out;
    }

    private static String at(List<String> list, int i) {
        return list == null || i >= list.size() ? null : list.get(i);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static Long blankId(String s) {
        return net.errs.internal.util.Boundary.idOrNull(s, "id");
    }
}
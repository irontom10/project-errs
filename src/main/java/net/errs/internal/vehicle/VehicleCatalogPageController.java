package net.errs.internal.vehicle;

import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Page routes for the vehicle dropdown catalogs (legacy System ->
 * System Utilities -> Edit Drop Down Lists: frmMakeList,
 * frmVehicleAddModelToList, frmVehicleEngSub, frmVehicleTransSub).
 * Nav item lives in the System menu (closest ERRS position).
 */
@Controller
public class VehicleCatalogPageController {

    private final VehicleCatalogService catalog;
    private final NavRegistry nav;
    private final ShopContext shop;

    public VehicleCatalogPageController(VehicleCatalogService catalog,
                                        NavRegistry nav, ShopContext shop) {
        this.catalog = catalog;
        this.nav = nav;
        this.shop = shop;
    }

    /** Tabbed catalog page (lists-r3): one grid per tab, shared q
     *  search and per-column filters/sorts inside each tab's live
     *  form. The tab parameter picks the served list; every tab keeps
     *  its own page/size/form state in the same URL. The add-model
     *  make dropdown still uses the unpaginated reference read. */
    @GetMapping("/system/vehicle-catalog")
    public String index(@RequestParam(defaultValue = "makes") String tab,
                        @RequestParam(required = false) String q,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "25") int size,
                        @RequestParam Map<String, String> form,
                        Model model) {
        shell(model);
        var columns = switch (tab) {
            case "makes" -> VehicleCatalogService.makeColumns();
            case "models" -> VehicleCatalogService.modelColumns();
            case "engines" -> VehicleCatalogService.engineColumns();
            case "transmissions"
                    -> VehicleCatalogService.transmissionColumns();
            default -> throw new ErrsException.Validation(
                    "Unknown vehicle catalog tab: " + tab);
        };
        var result = switch (tab) {
            case "makes" -> catalog.makeGridPage(q, page, size, form);
            case "models" -> catalog.modelGridPage(q, page, size, form);
            case "engines" -> catalog.engineGridPage(q, page, size, form);
            default -> catalog.transmissionGridPage(q, page, size, form);
        };
        String fallback = switch (tab) {
            case "models" -> "make";
            case "engines" -> "engine";
            case "transmissions" -> "description";
            default -> "make";
        };
        model.addAttribute("tab", tab);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort", ListGrid.sort(form, columns, fallback));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("makes", catalog.makes());
        model.addAttribute("title", "Vehicle Catalog");
        return "internal/pages/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/makes")
    public String addMake(@RequestParam Map<String, String> form) {
        catalog.addMake(form.get("name"));
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/models")
    public String addModel(@RequestParam Map<String, String> form) {
        Long makeId = Boundary.idOrNull(form.get("makeId"), "makeId");
        catalog.addModel(makeId, form.get("name"));
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/engines")
    public String addEngine(@RequestParam Map<String, String> form) {
        catalog.addEngine(form.get("description"));
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/transmissions")
    public String addTransmission(@RequestParam Map<String, String> form) {
        catalog.addTransmission(form.get("code"),
                form.get("description"));
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/makes/{id:\\d+}/delete")
    public String deleteMake(@PathVariable long id) {
        catalog.deleteMake(id);
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/models/{id:\\d+}/delete")
    public String deleteModel(@PathVariable long id) {
        catalog.deleteModel(id);
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/engines/{id:\\d+}/delete")
    public String deleteEngine(@PathVariable long id) {
        catalog.deleteEngine(id);
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/transmissions/{id:\\d+}/delete")
    public String deleteTransmission(@PathVariable long id) {
        catalog.deleteTransmission(id);
        return "redirect:/system/vehicle-catalog";
    }

    private void shell(Model model) {
        model.addAttribute("menus", nav.all());
        model.addAttribute("fileItems", HomeController.FILE_ITEMS);
        model.addAttribute("shopName", shop.shopName());
        model.addAttribute("userId", "dev");
        model.addAttribute("shopPhone", shop.phone());
    }
}
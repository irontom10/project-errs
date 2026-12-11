package net.errs.internal.vehicle;

import java.util.Map;
import net.errs.common.nav.NavRegistry;
import net.errs.common.web.HomeController;
import net.errs.common.web.ShopContext;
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

    @GetMapping("/system/vehicle-catalog")
    public String index(@RequestParam(required = false) String q,
                        Model model) {
        shell(model);
        String like = q == null ? "" : q.trim().toLowerCase();
        model.addAttribute("makes",
                filter(catalog.makes(), like,
                        VehicleCatalogService.MakeRow::name));
        model.addAttribute("models",
                filter(catalog.models(), like,
                        r -> r.makeName() + " " + r.name()));
        model.addAttribute("engines",
                filter(catalog.engines(), like,
                        VehicleCatalogService.EngineRow::description));
        model.addAttribute("transmissions",
                filter(catalog.transmissions(), like,
                        r -> r.code() + " " + r.description()));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "Vehicle Catalog");
        return "internal/pages/system/vehicle-catalog";
    }

    private static <T> java.util.List<T> filter(java.util.List<T> rows,
            String like, java.util.function.Function<T, String> text) {
        if (like.isEmpty()) {
            return rows;
        }
        java.util.List<T> out = new java.util.ArrayList<>();
        for (T r : rows) {
            if (text.apply(r).toLowerCase().contains(like)) {
                out.add(r);
            }
        }
        return out;
    }

    @PostMapping("/system/vehicle-catalog/makes")
    public String addMake(@RequestParam Map<String, String> form) {
        catalog.addMake(form.get("name"));
        return "redirect:/system/vehicle-catalog";
    }

    @PostMapping("/system/vehicle-catalog/models")
    public String addModel(@RequestParam Map<String, String> form) {
        Long makeId = form.get("makeId") == null
                || form.get("makeId").isBlank()
                ? null : Long.valueOf(form.get("makeId"));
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
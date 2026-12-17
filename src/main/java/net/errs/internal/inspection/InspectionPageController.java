package net.errs.internal.inspection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;
import net.errs.internal.vehicle.VehicleService;
import net.errs.internal.workorder.WorkOrderViewService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Vehicle safety inspection pages — legacy frmWOSafeSub parity lane.
 *
 * <p>frmWOSafeSub was a subform of the legacy WO edit form (corpus
 * 3061 ~sq_cfrmWorkordersEdit~sq_cfrmWOSafeSub; kb/11 records it as an
 * ORPHAN with no mapped main-menu path), so this module registers no
 * menubar dropdown: the template library hangs off the WO detail Work
 * Order menu ("Safety Inspection") and the vehicle detail toolbar, and
 * the recording form is reached per WO / per asset. Work order and
 * vehicle data are read through the workorder/vehicle services
 * read-only; all writes land in the baseline inspection tables.</p>
 */
@Controller
public class InspectionPageController {

    private final InspectionService inspections;
    private final WorkOrderViewService workOrders;
    private final VehicleService vehicles;

    public InspectionPageController(InspectionService inspections,
                                    WorkOrderViewService workOrders,
                                    VehicleService vehicles) {
        this.inspections = inspections;
        this.workOrders = workOrders;
        this.vehicles = vehicles;
    }

    // ------------------------------------------------------------------
    // Template library
    // ------------------------------------------------------------------

    @GetMapping("/workorders/safety-inspection-templates")
    public String library(@RequestParam(required = false) String q,
                          Model model) {
        inspections.ensureDefaultTemplate();
        model.addAttribute("rows", inspections.listTemplates(q));
        model.addAttribute("q", q == null ? "" : q.trim());
        model.addAttribute("title", "Inspection Templates");
        return "internal/pages/inspection/templates";
    }

    @GetMapping("/workorders/safety-inspection-templates/new")
    public String newTemplate(Model model) {
        model.addAttribute("template", null);
        model.addAttribute("items", List.<InspectionService.ItemRow>of());
        model.addAttribute("title", "New Inspection Template");
        return "internal/pages/inspection/template-edit";
    }

    @PostMapping("/workorders/safety-inspection-templates")
    public String createTemplate(@RequestParam MultiValueMap<String, String> form) {
        long id = inspections.createTemplate(
                first(form, "code"), first(form, "name"), items(form));
        return "redirect:/workorders/safety-inspection-templates/" + id;
    }

    @GetMapping("/workorders/safety-inspection-templates/{id}")
    public String editTemplate(@PathVariable long id, Model model) {
        InspectionService.TemplateDetail detail = inspections.template(id);
        model.addAttribute("template", detail.template());
        model.addAttribute("items", detail.items());
        model.addAttribute("title", "Inspection Template "
                + detail.template().code());
        return "internal/pages/inspection/template-edit";
    }

    @PostMapping("/workorders/safety-inspection-templates/{id}")
    public String updateTemplate(@PathVariable long id,
                                 @RequestParam MultiValueMap<String, String> form) {
        inspections.updateTemplate(id, first(form, "code"),
                first(form, "name"), "on".equals(first(form, "active")),
                items(form));
        return "redirect:/workorders/safety-inspection-templates";
    }

    @PostMapping("/workorders/safety-inspection-templates/{id}/delete")
    public String deleteTemplate(@PathVariable long id) {
        inspections.deleteTemplate(id);
        return "redirect:/workorders/safety-inspection-templates";
    }

    // ------------------------------------------------------------------
    // Recording workflow — per work order (frmWOSafeSub surface)
    // ------------------------------------------------------------------

    @GetMapping("/workorders/{id}/safety-inspection")
    public String woForm(@PathVariable long id,
                         @RequestParam(required = false) Long template,
                         @RequestParam(required = false) Long inspection,
                         @RequestParam(required = false) Long saved,
                         Model model) {
        // Read-only WO head through the workorder service (shop-scoped,
        // NotFound contract for foreign/deleted WOs).
        Map<String, Object> wo = workOrders.detail(id);
        String label = "Work Order " + wo.get("number");
        Object vehicle = wo.get("vehicle");
        if (vehicle != null && !vehicle.toString().isBlank()) {
            label += " — " + vehicle;
        }
        fillForm(model, label, id, null, template, inspection, saved);
        model.addAttribute("title", "Safety Inspection");
        return "internal/pages/inspection/form";
    }

    @PostMapping("/workorders/{id}/safety-inspection")
    public String woRecord(@PathVariable long id,
                           @RequestParam Map<String, String> form) {
        long inspectionId = inspections.recordInspection(
                id, 0, templateId(form), notes(form), itemValues(form));
        return "redirect:/workorders/" + id
                + "/safety-inspection?saved=" + inspectionId;
    }

    // ------------------------------------------------------------------
    // Recording workflow — per asset (vehicle detail)
    // ------------------------------------------------------------------

    @GetMapping("/vehicles/{id}/safety-inspection")
    public String vehicleForm(@PathVariable long id,
                              @RequestParam(required = false) Long template,
                              @RequestParam(required = false) Long inspection,
                              @RequestParam(required = false) Long saved,
                              Model model) {
        VehicleService.VehicleRow vehicle = vehicles.get(id);
        String label = vehicle.unit().isBlank()
                ? (vehicle.make() + " " + vehicle.model()).trim()
                : vehicle.unit();
        if (label.isBlank()) {
            label = "Vehicle " + id;
        }
        fillForm(model, "Vehicle " + label, null, id, template,
                inspection, saved);
        model.addAttribute("title", "Safety Inspection");
        return "internal/pages/inspection/form";
    }

    @PostMapping("/vehicles/{id}/safety-inspection")
    public String vehicleRecord(@PathVariable long id,
                                @RequestParam Map<String, String> form) {
        long inspectionId = inspections.recordInspection(
                null, id, templateId(form), notes(form), itemValues(form));
        return "redirect:/vehicles/" + id
                + "/safety-inspection?saved=" + inspectionId;
    }

    // ------------------------------------------------------------------
    // Shared form model
    // ------------------------------------------------------------------

    private void fillForm(Model model, String label, Long workOrderId,
                          Long assetId, Long template, Long inspection,
                          Long saved) {
        inspections.ensureDefaultTemplate();
        List<InspectionService.TemplateRow> active =
                inspections.listTemplates("").stream()
                .filter(InspectionService.TemplateRow::active)
                .toList();
        model.addAttribute("subject", label);
        model.addAttribute("templates", active);
        model.addAttribute("workOrderId", workOrderId);
        model.addAttribute("assetId", assetId);
        // Precomputed so the template never nests @{} link expressions
        // inside a multi-line ternary (attoparser rejects that shape).
        model.addAttribute("formAction", workOrderId != null
                ? "/workorders/" + workOrderId + "/safety-inspection"
                : "/vehicles/" + assetId + "/safety-inspection");

        InspectionService.TemplateDetail selected = null;
        if (template != null) {
            selected = inspections.template(template);
        } else if (!active.isEmpty()) {
            selected = inspections.template(active.getFirst().id());
        }
        model.addAttribute("selected", selected);
        if (selected != null) {
            List<InspectionService.ItemRow> tires = new ArrayList<>();
            List<InspectionService.ItemRow> checks = new ArrayList<>();
            for (InspectionService.ItemRow item : selected.items()) {
                if (InspectionService.isTireItem(item.code())) {
                    tires.add(item);
                } else {
                    checks.add(item);
                }
            }
            model.addAttribute("tireItems", tires);
            model.addAttribute("checkItems", checks);
            model.addAttribute("defaultTemplate",
                    InspectionService.DEFAULT_TEMPLATE_CODE
                            .equals(selected.template().code()));
        }

        model.addAttribute("history", workOrderId != null
                ? inspections.inspectionsForWorkOrder(workOrderId)
                : inspections.inspectionsForAsset(assetId));

        Long viewId = saved != null ? saved : inspection;
        model.addAttribute("detail", viewId == null ? null
                : inspections.inspection(viewId, workOrderId));
    }

    /** Parse the optional template selector; a blank value stays null
     *  so the service rejects it as a 400 (never a raw NOT NULL). */
    private static Long templateId(Map<String, String> form) {
        String raw = form.get("templateId");
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "inspection template invalid: " + raw);
        }
    }

    private static String notes(Map<String, String> form) {
        return form.get("notes");
    }

    /** Form fields named item.<code> become the code -> value map. */
    private static Map<String, String> itemValues(Map<String, String> form) {
        Map<String, String> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (e.getKey().startsWith("item.")) {
                values.put(e.getKey().substring("item.".length()),
                        e.getValue());
            }
        }
        return values;
    }

    private static String first(MultiValueMap<String, String> form,
                                String key) {
        List<String> values = form.get(key);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    /** Zip the parallel item editor arrays into item forms; blank rows
     *  are dropped by the service. */
    private static List<InspectionService.ItemForm> items(
            MultiValueMap<String, String> form) {
        List<String> codes = form.getOrDefault("itemCode", List.of());
        List<String> labels = form.getOrDefault("itemLabel", List.of());
        List<String> kinds = form.getOrDefault("itemKind", List.of());
        List<String> units = form.getOrDefault("itemUnit", List.of());
        List<InspectionService.ItemForm> items = new ArrayList<>();
        for (int i = 0; i < codes.size(); i++) {
            items.add(new InspectionService.ItemForm(
                    codes.get(i),
                    i < labels.size() ? labels.get(i) : null,
                    i < kinds.size() ? kinds.get(i) : null,
                    i < units.size() ? units.get(i) : null));
        }
        return items;
    }
}

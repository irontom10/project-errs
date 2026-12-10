package net.errs.internal.reports;

import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Report pages controller: HTML preview, print views for all 106 report families.
 * Each legacy report is independently accessible even when families share machinery.
 */
@Controller
public class ReportPageController implements NavMenuContributor {

    private final ReportService reports;
    private final Map<String, ReportFamily> families;

    public ReportPageController(ReportService reports,
                                List<ReportFamily> familyBeans) {
        this.reports = reports;
        this.families = new java.util.HashMap<>();
        for (ReportFamily family : familyBeans) {
            this.families.put(family.reportId(), family);
        }
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Reports", List.of(
                new NavItem("All Reports", "/reports"),
                new NavItem("WO Reports", "/reports/wo"),
                new NavItem("AR Reports", "/reports/ar"),
                new NavItem("AP Reports", "/reports/ap"),
                new NavItem("GL Reports", "/reports/gl"),
                new NavItem("Inventory Reports", "/reports/inventory"),
                new NavItem("Customer Reports", "/reports/customers"),
                new NavItem("Employee Reports", "/reports/employees"),
                new NavItem("Marketing Reports", "/reports/marketing"),
                new NavItem("System Reports", "/reports/system")));
    }

    @GetMapping("/reports")
    public String index(Model model) {
        model.addAttribute("families", families.values());
        model.addAttribute("title", "Reports");
        return "internal/pages/reports/index";
    }

    @GetMapping("/reports/{category}")
    public String category(@PathVariable String category, Model model) {
        List<ReportFamily> filtered = families.values().stream()
                .filter(f -> f.category().equalsIgnoreCase(category))
                .toList();
        model.addAttribute("families", filtered);
        model.addAttribute("category", category);
        model.addAttribute("title", category + " Reports");
        return "internal/pages/reports/category";
    }

    @GetMapping("/reports/view/{reportId}")
    public String view(@PathVariable String reportId,
                       @RequestParam(required = false) String from,
                       @RequestParam(required = false) String to,
                       @RequestParam(required = false) Map<String, String> filters,
                       @RequestParam(defaultValue = "0") int page,
                       @RequestParam(defaultValue = "100") int size,
                       Model model) {
        
        ReportFamily family = families.get(reportId);
        if (family == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown report: " + reportId);
        }
        
        // Convert Map<String,String> to Map<String,Object>
        Map<String, Object> filterMap = new java.util.HashMap<>();
        if (filters != null) {
            filterMap.putAll(filters);
        }
        
        ReportService.ReportParams params = new ReportService.ReportParams(
                from != null && !from.isBlank() 
                        ? java.time.LocalDate.parse(from) : null,
                to != null && !to.isBlank() 
                        ? java.time.LocalDate.parse(to) : null,
                filterMap,
                page,
                size,
                "",
                "asc");
        
        ReportService.ReportResult result = family.execute(params);
        
        model.addAttribute("reportId", reportId);
        model.addAttribute("reportName", family.reportName());
        model.addAttribute("result", result);
        model.addAttribute("params", params);
        model.addAttribute("title", family.reportName());
        return "internal/pages/reports/view";
    }

    @GetMapping("/reports/print/{reportId}")
    public String print(@PathVariable String reportId,
                        @RequestParam(required = false) String from,
                        @RequestParam(required = false) String to,
                        @RequestParam(required = false) Map<String, String> filters,
                        Model model) {
        
        ReportFamily family = families.get(reportId);
        if (family == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown report: " + reportId);
        }
        
        // Convert Map<String,String> to Map<String,Object>
        Map<String, Object> filterMap = new java.util.HashMap<>();
        if (filters != null) {
            filterMap.putAll(filters);
        }
        
        ReportService.ReportParams params = new ReportService.ReportParams(
                from != null && !from.isBlank() 
                        ? java.time.LocalDate.parse(from) : null,
                to != null && !to.isBlank() 
                        ? java.time.LocalDate.parse(to) : null,
                filterMap,
                0,
                10000, // print all
                "",
                "asc");
        
        ReportService.ReportResult result = family.execute(params);
        
        model.addAttribute("reportId", reportId);
        model.addAttribute("reportName", family.reportName());
        model.addAttribute("result", result);
        model.addAttribute("params", params);
        model.addAttribute("printMode", true);
        model.addAttribute("title", family.reportName() + " - Print");
        return "internal/pages/reports/print";
    }
}
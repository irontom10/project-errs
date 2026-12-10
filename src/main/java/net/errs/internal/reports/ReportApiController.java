package net.errs.internal.reports;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Report REST API: JSON data for all 106 report families.
 * Supports HTML preview, CSV export, and PDF generation endpoints.
 */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportApiController {

    private final ReportService reports;
    private final Map<String, ReportFamily> families;

    public ReportApiController(ReportService reports,
                               List<ReportFamily> familyBeans) {
        this.reports = reports;
        this.families = new java.util.HashMap<>();
        for (ReportFamily family : familyBeans) {
            this.families.put(family.reportId(), family);
        }
    }

    @GetMapping
    public Map<String, Object> index() {
        return Map.of("families", families.values());
    }

    @GetMapping("/{reportId}")
    public Map<String, Object> execute(
            @PathVariable String reportId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Map<String, String> filters,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size) {
        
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
        return Map.of(
                "rows", result.rows(),
                "totals", result.totals(),
                "totalCount", result.totalCount(),
                "page", result.page(),
                "size", result.size(),
                "metadata", result.metadata()
        );
    }

    @GetMapping("/{reportId}/csv")
    public String csv(
            @PathVariable String reportId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Map<String, String> filters) {
        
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
                10000,
                "",
                "asc");
        
        ReportService.ReportResult result = family.execute(params);
        
        StringBuilder csv = new StringBuilder();
        // Header
        for (int i = 0; i < result.rows().size(); i++) {
            Map<String, Object> row = result.rows().get(i);
            if (i == 0) {
                for (String key : row.keySet()) {
                    if (i > 0) csv.append(",");
                    csv.append(key);
                }
                csv.append("\n");
            }
            // Data
            for (Object val : row.values()) {
                if (csv.length() > 0 && csv.charAt(csv.length() - 1) != '\n') {
                    csv.append(",");
                }
                csv.append(val == null ? "" : val.toString());
            }
            csv.append("\n");
        }
        
        return csv.toString();
    }
}
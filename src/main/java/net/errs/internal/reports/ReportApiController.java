package net.errs.internal.reports;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Report REST API: JSON data for all 119 report families (263 legacy
 * report names). Supports HTML preview, CSV export, PDF generation.
 */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportApiController {

    private final ReportService reports;
    private final ReportPdfService pdf;
    private final Map<String, ReportFamily> families;

    public ReportApiController(ReportService reports,
                               ReportPdfService pdf,
                               List<ReportFamily> familyBeans) {
        this.reports = reports;
        this.pdf = pdf;
        this.families = new java.util.HashMap<>();
        for (ReportFamily family : familyBeans) {
            this.families.put(family.reportId(), family);
        }
    }

    @GetMapping
    public Map<String, Object> index() {
        // Explicit DTOs: ReportFamily is an interface — Jackson sees no
        // bean properties on it, so raw instances serialize as {}.
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (ReportFamily f : families.values()) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("reportId", f.reportId());
            m.put("reportName", f.reportName());
            m.put("category", f.category());
            m.put("legacyReportNames", f.legacyReportNames());
            out.add(m);
        }
        out.sort(java.util.Comparator.comparing(
                m -> String.valueOf(m.get("category"))
                        + "/" + m.get("reportId")));
        return Map.of("families", out);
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

    @GetMapping(value = "/{reportId}/csv", produces = "text/csv")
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
        // Header from the first row's keys (comma-separated, quoted as needed)
        if (!result.rows().isEmpty()) {
            Map<String, Object> first = result.rows().get(0);
            csv.append(csvJoin(new java.util.ArrayList<>(first.keySet())))
                    .append("\n");
            for (Map<String, Object> row : result.rows()) {
                csv.append(csvJoin(new java.util.ArrayList<>(
                        row.values().stream()
                                .map(v -> v == null ? "" : v.toString())
                                .toList())))
                        .append("\n");
            }
        }

        return csv.toString();
    }

    /** RFC 4180 join: comma-separated, fields containing comma/quote/
     *  newline are double-quoted with inner quotes doubled. */
    private static String csvJoin(java.util.List<String> fields) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                sb.append(",");
            }
            String f = fields.get(i);
            if (f.contains(",") || f.contains("\"") || f.contains("\n")) {
                sb.append("\"").append(f.replace("\"", "\"\"")).append("\"");
            } else {
                sb.append(f);
            }
        }
        return sb.toString();
    }

    @GetMapping(value = "/{reportId}/pdf", produces = "application/pdf")
    public ResponseEntity<byte[]> pdf(
            @PathVariable String reportId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String copies,
            @RequestParam(required = false) Map<String, String> filters) {

        ReportFamily family = families.get(reportId);
        if (family == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown report: " + reportId);
        }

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
        StringBuilder meta = new StringBuilder();
        if (from != null && !from.isBlank()) {
            meta.append("From: ").append(from);
        }
        if (to != null && !to.isBlank()) {
            if (meta.length() > 0) {
                meta.append("  ");
            }
            meta.append("To: ").append(to);
        }
        if (!filterMap.isEmpty()) {
            if (meta.length() > 0) {
                meta.append("  ");
            }
            meta.append("Filters: ").append(filterMap);
        }

        byte[] bytes = pdf.render(family.reportName(), meta.toString(),
                result, family.columns(), ReportService.clampCopies(copies));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + reportId + ".pdf\"")
                .body(bytes);
    }
}

package net.errs.internal.reports;

import java.util.List;
import java.util.Map;
import net.errs.internal.util.Boundary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Report REST API: JSON data for all 107 report families (263 legacy
 * report names). Supports HTML preview, CSV export, PDF generation.
 */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportApiController {

    private final ReportService reports;
    private final ReportPdfService pdf;
    private final ReportDocumentService documents;
    private final Map<String, ReportFamily> families;

    public ReportApiController(ReportService reports,
                               ReportPdfService pdf,
                               ReportDocumentService documents,
                               List<ReportFamily> familyBeans) {
        this.reports = reports;
        this.pdf = pdf;
        this.documents = documents;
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
        Map<String, Object> filterMap = ReportService.reportFilters(filters);
        
        ReportService.ReportParams params = new ReportService.ReportParams(
                Boundary.date(from, "from"),
                Boundary.date(to, "to"),
                filterMap,
                page,
                ReportService.interactiveSize(size),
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
    public ResponseEntity<String> downloadCsv(
            @PathVariable String reportId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Map<String, String> filters) {
        String body = csv(reportId, from, to, filters);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + reportId + ".csv\"")
                .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
                .body(body);
    }

    public String csv(String reportId, String from, String to, Map<String, String> filters) {
        ReportFamily family = families.get(reportId);
        if (family == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown report: " + reportId);
        }

        // Convert Map<String,String> to Map<String,Object>
        Map<String, Object> filterMap = ReportService.reportFilters(filters);

        ReportService.ReportParams params = new ReportService.ReportParams(
                Boundary.date(from, "from"),
                Boundary.date(to, "to"),
                filterMap,
                0,
                ReportService.MAX_EXPORT_ROWS,
                "",
                "asc");

        ReportService.ReportResult result = ReportService.export(family, params);

        List<String> keys = family.columns().stream()
                .map(ReportService.Column::key).toList();
        StringBuilder csv = new StringBuilder();
        csv.append(csvJoin(keys)).append("\r\n");
        for (Map<String, Object> row : result.rows()) {
            List<String> values = keys.stream().map(key -> {
                Object value = row.get(key);
                return value == null ? "" : value.toString();
            }).toList();
            csv.append(csvJoin(values)).append("\r\n");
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
            if (f.contains(",") || f.contains("\"") || f.contains("\n") || f.contains("\r")) {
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

        Map<String, Object> filterMap = ReportService.reportFilters(filters);

        ReportService.ReportParams params = new ReportService.ReportParams(
                Boundary.date(from, "from"),
                Boundary.date(to, "to"),
                filterMap,
                0,
                ReportService.MAX_EXPORT_ROWS,
                "",
                "asc");

        // kb/16 single-record documents: the PDF route renders the
        // same document the print page does. A record parameter
        // selects it; without one the first candidate (what the
        // selector's top Print link offers) is rendered, because a
        // PDF has no room for a selector screen.
        String docKind = ReportDocumentService.docKindOf(reportId);
        if (docKind != null) {
            String recordKey = ReportDocumentService.recordKeyOf(docKind);
            String record = ReportDocumentService.filterText(
                    filterMap, recordKey);
            if (record == null) {
                ReportService.ReportResult candidates = family.execute(
                        new ReportService.ReportParams(params.from(),
                                params.to(), params.filters(), 0, 1,
                                "", "asc"));
                if (candidates.rows().isEmpty()) {
                    throw new net.errs.engine.ErrsException.Validation(
                            "no records match the criteria for "
                            + reportId);
                }
                Object first = candidates.rows().get(0)
                        .get(ReportDocumentService.rowKeyOf(docKind));
                record = first == null ? null : first.toString();
            }
            if (record == null || record.isBlank()) {
                throw new net.errs.engine.ErrsException.Validation(
                        "record not found for " + reportId);
            }
            Map<String, Object> document = switch (docKind) {
                case "invoice" -> documents.invoice(record);
                case "estimate" -> documents.estimate(record);
                default -> documents.worksheet(record,
                        !"false".equals(ReportDocumentService
                                .filterText(filterMap, "withPL")),
                        ReportDocumentService.filterText(
                                filterMap, "mech"));
            };
            byte[] docBytes = pdf.renderDocument(document,
                    ReportService.printedOn(),
                    ReportService.clampCopies(copies));
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + reportId
                            + ".pdf\"")
                    .body(docBytes);
        }

        ReportService.ReportResult result = ReportService.export(family, params);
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
                result, family.columns(), ReportService.clampCopies(copies),
                ReportService.printedOn());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + reportId + ".pdf\"")
                .body(bytes);
    }
}

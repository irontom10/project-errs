package net.errs.internal.reports;

import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Report pages controller: HTML preview, print views for all 107 report families.
 * Each legacy report is independently accessible even when families share machinery.
 */
@Controller
public class ReportPageController implements NavMenuContributor {

    private final ReportService reports;
    private final ReportDocumentService documents;
    private final Map<String, ReportFamily> families;

    public ReportPageController(ReportService reports,
                                ReportDocumentService documents,
                                List<ReportFamily> familyBeans) {
        this.reports = reports;
        this.documents = documents;
        this.families = new java.util.HashMap<>();
        for (ReportFamily family : familyBeans) {
            this.families.put(family.reportId(), family);
        }
    }

    /** Legacy Reports/Marketing dropdown (kb/07 live sweep):
     * Customer / Vehicle / Inventory / Repair Order / Daily Closing /
     * Profit Producer. */
    @Override
    public NavMenu menu() {
        return new NavMenu("Reports/Marketing", List.of(
                new NavItem("Customer", "/reports/Customers"),
                new NavItem("Vehicle", "/reports/Vehicle"),
                new NavItem("Inventory", "/reports/Parts-Inventory"),
                new NavItem("Repair Order", "/reports/WO"),
                new NavItem("Daily Closing", "/reports/daily-closing"),
                new NavItem("Profit Producer", "/reports/Marketing"),
                new NavItem("Reminders", "/reminders")));
    }

    /** Legacy frmDailyClosingTotals dialog: Between dates + the
     * frmWhichOnes option groups (kb/07). */
    @GetMapping("/reports/daily-closing")
    public String dailyClosingDialog(Model model) {
        model.addAttribute("title", "Daily Closing");
        return "internal/pages/reports/daily-closing";
    }

    @GetMapping("/reports")
    public String index(Model model) {
        model.addAttribute("families", families.values().stream()
                .sorted(java.util.Comparator.comparing(ReportFamily::category)
                        .thenComparing(ReportFamily::reportName)).toList());
        model.addAttribute("title", "Reports");
        return "internal/pages/reports/index";
    }

    @GetMapping("/reports/{category}")
    public String category(@PathVariable String category, Model model) {
        List<ReportFamily> filtered = families.values().stream()
                .filter(f -> f.category().equalsIgnoreCase(category))
                .sorted(java.util.Comparator.comparing(ReportFamily::reportName))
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
        Map<String, Object> filterMap = ReportService.reportFilters(filters);
        
        ReportService.ReportParams params = new ReportService.ReportParams(
                Boundary.date(from, "from"),
                Boundary.date(to, "to"),
                filterMap,
                page,
                ReportService.interactiveSize(size),
                "",
                "asc");
        
        boolean needsCriteria = "inventory-single-ro".equals(reportId)
                && (filters == null || filters.getOrDefault("part", "").isBlank()
                        || filters.getOrDefault("wo", "").isBlank());
        model.addAttribute("needsCriteria", needsCriteria);
        ReportService.ReportResult result = needsCriteria
                ? new ReportService.ReportResult(List.of(), Map.of(), 0, page, params.size(), Map.of())
                : family.execute(params);
        
        model.addAttribute("reportId", reportId);
        model.addAttribute("reportName", family.reportName());
        model.addAttribute("result", result);
        model.addAttribute("columns", family.columns());
        model.addAttribute("params", params);
        List<ReportCriteria.Field> extraCriteria = ReportCriteria.forReport(reportId);
        model.addAttribute("extraCriteria", extraCriteria);
        model.addAttribute("extraCriteriaKeys", extraCriteria.stream()
                .map(ReportCriteria.Field::key).toList());
        model.addAttribute("title", family.reportName());
        return "internal/pages/reports/view";
    }

    @GetMapping("/reports/print/{reportId}")
    public String print(@PathVariable String reportId,
                        @RequestParam(required = false) String from,
                        @RequestParam(required = false) String to,
                        @RequestParam(required = false) String copies,
                        @RequestParam(required = false) Map<String, String> filters,
                        Model model) {
        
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

        // Legacy single-record documents (kb/16 rep_inv_print /
        // rep_est_print / rep_mechsheet): wo-invoice, wo-estimate and
        // mech-worksheet print ONE record as a paper document. A
        // record parameter selects it; without one the route offers a
        // record selector over the family's own rows. The list export
        // path below is untouched for every other family.
        String docKind = ReportDocumentService.docKindOf(reportId);
        if (docKind != null) {
            String recordKey = ReportDocumentService.recordKeyOf(docKind);
            String record = ReportDocumentService.filterText(
                    filterMap, recordKey);
            if (record != null) {
                Map<String, Object> document = switch (docKind) {
                    case "invoice" -> documents.invoice(record);
                    case "estimate" -> documents.estimate(record);
                    default -> documents.worksheet(record,
                            !"false".equals(ReportDocumentService
                                    .filterText(filterMap, "withPL")),
                            ReportDocumentService.filterText(
                                    filterMap, "mech"));
                };
                model.addAttribute("document", document);
                model.addAttribute("reportId", reportId);
                model.addAttribute("reportName", family.reportName());
                model.addAttribute("params", params);
                model.addAttribute("copies",
                        ReportService.clampCopies(copies));
                model.addAttribute("printedOn", printedOn());
                model.addAttribute("title",
                        family.reportName() + " - Print");
                return "internal/pages/reports/print";
            }
            // selector: bounded candidates from the family itself so
            // criteria (from/to/q/...) behave exactly like the list.
            ReportService.ReportResult candidates = family.execute(
                    new ReportService.ReportParams(params.from(),
                            params.to(), params.filters(), 0, 200,
                            "", "asc"));
            model.addAttribute("selector", Map.of(
                    "recordKey", recordKey,
                    "rowKey", ReportDocumentService.rowKeyOf(docKind),
                    "columns", selectorColumns(family, docKind),
                    "rows", candidates.rows()));
            model.addAttribute("reportId", reportId);
            model.addAttribute("reportName", family.reportName());
            model.addAttribute("params", params);
            model.addAttribute("title",
                    family.reportName() + " - Print");
            return "internal/pages/reports/print";
        }

        ReportService.ReportResult result = ReportService.export(family, params);

        // legacy frmSelectLabel (pCols/pStart) label-sheet selection
        // for the parts barcode/tag feed. Parsed here (digit-only,
        // bounded) so the print template needs no regex escapes.
        Integer labelCols = null;
        int labelStart = 1;
        if ("parts-barcode".equals(reportId)) {
            labelCols = parsePositiveInt(
                    filters == null ? null : filters.get("pCols"), 12);
            Integer st = parsePositiveInt(
                    filters == null ? null : filters.get("pStart"), 4);
            if (st != null) {
                labelStart = st;
            }
        }
        model.addAttribute("labelCols", labelCols);
        model.addAttribute("labelStart", labelStart);
        
        model.addAttribute("reportId", reportId);
        model.addAttribute("reportName", family.reportName());
        model.addAttribute("result", result);
        model.addAttribute("columns", family.columns());
        model.addAttribute("params", params);
        // legacy frmCopysToPrint: number of print copies (1..5)
        model.addAttribute("copies", ReportService.clampCopies(copies));
        model.addAttribute("printLayout", printLayoutOf(reportId));
        model.addAttribute("printedOn", printedOn());
        model.addAttribute("title", family.reportName() + " - Print");
        return "internal/pages/reports/print";
    }

    /** Per-family print layout metadata (kb/16): null = plain list
     *  table; "stock-sheet" = the legacy inventory worksheet
     *  write-in grid. The label sheet stays driven by the parsed
     *  frmSelectLabel pCols/pStart selection, and the vehicle header
     *  by the family's own result metadata — so the template holds
     *  no reportId comparisons beyond the form action. */
    private static String printLayoutOf(String reportId) {
        return "inventory-worksheet".equals(reportId)
                ? "stock-sheet" : null;
    }

    /** Legacy footer date: shared with the PDF route so browser
     *  print and PDF footers always agree. */
    private static String printedOn() {
        return ReportService.printedOn();
    }

    /** Candidate columns of the record selector, taken from the
     *  family's own column metadata so labels never drift. */
    private static List<ReportService.Column> selectorColumns(
            ReportFamily family, String docKind) {
        List<String> keys = switch (docKind) {
            case "invoice" -> List.of("invoiceNumber", "woNumber",
                    "customer", "invoiceDate");
            case "estimate" -> List.of("estimateNumber", "estimateDate",
                    "customer");
            default -> List.of("woNumber", "employee");
        };
        return family.columns().stream()
                .filter(c -> keys.contains(c.key())).toList();
    }

    /** Digit-only positive integer (frmSelectLabel pCols/pStart);
     *  null when absent, oversized or not a positive number. */
    private static Integer parsePositiveInt(String v, int maxDigits) {
        if (v == null || v.isEmpty() || v.length() > maxDigits) {
            return null;
        }
        int n = 0;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            n = n * 10 + (c - '0');
            if (n <= 0) {
                return null;
            }
        }
        return n;
    }
}
package net.errs.internal.reports.customers;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.errs.internal.reports.ReportService;
import net.errs.internal.util.Boundary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Legacy frmCustomerReports controller (kb/16 1-1 remake): the
 * Reports/Marketing -> Customer Reports selector dialog. The dialog
 * page renders the two legacy panels (criteria + output); Continue
 * dispatches to the mapped report family (Preview/Print) or to the
 * population outputs (Mailing Labels / Postcards / Data File), which
 * render the staged customer set exactly like the legacy
 * tblTempCustomerReports feed. Exit returns to the reports menu.
 */
@Controller
public class CustomerReportSelectorController {

    private final CustomerReportSelectorService selector;

    public CustomerReportSelectorController(
            CustomerReportSelectorService selector) {
        this.selector = selector;
    }

    /** The selector dialog itself (exact-match route: beats the
     *  generic /reports/{category} category page, matching the legacy
     *  menu which opens the dialog directly). */
    @GetMapping("/reports/Customers")
    public String dialog(Model model) {
        model.addAttribute("title", "Customer Reports");
        model.addAttribute("exitHref", "/reports");
        model.addAttribute("sources", selector.sourceValues());
        model.addAttribute("types", selector.typeValues());
        return "internal/pages/reports/customer-reports";
    }

    /** Continue: dispatch the dialog selection. Preview/Print redirect
     *  into the mapped family's view/print routes; the population
     *  outputs redirect into their own routes with the criteria. */
    @GetMapping("/reports/Customers/run")
    public String run(@RequestParam(required = false) String criteria,
                      @RequestParam(required = false) String from,
                      @RequestParam(required = false) String to,
                      @RequestParam(required = false) String customer,
                      @RequestParam(required = false) String source,
                      @RequestParam(required = false) String type,
                      @RequestParam(required = false) String output,
                      @RequestParam(required = false) String postType,
                      @RequestParam(required = false) String fileType,
                      @RequestParam(required = false) String fileName) {
        CustomerReportSelectorService.Target target =
                selector.dispatch(parseCriteria(criteria, from, to,
                        customer, source, type),
                        parseOutput(output, postType, fileType, fileName));
        UriComponentsBuilder url;
        if (target.reportId() != null) {
            url = UriComponentsBuilder.fromPath("/reports/"
                    + target.reportRoute() + "/" + target.reportId());
            carry(url, "from", target.from());
            carry(url, "to", target.to());
            target.filters().forEach((k, v) -> carry(url, k, v));
        } else {
            url = UriComponentsBuilder.fromPath(
                    "/reports/Customers/" + target.kind());
            carry(url, "criteria", criteria);
            carry(url, "from", target.from());
            carry(url, "to", target.to());
            carry(url, "customer", customer);
            carry(url, "source", source);
            carry(url, "type", type);
            if (target.kind().equals("postcards")) {
                carry(url, "postType", postType);
            }
            if (target.kind().equals("datafile")) {
                carry(url, "fileType", fileType);
                carry(url, "fileName", fileName);
            }
        }
        return "redirect:" + url.build().encode(
                StandardCharsets.UTF_8).toUriString();
    }

    /** Mailing Labels output: the staged population as label blocks
     *  (legacy rptMailingLabels Detail formula: CompanyName / CustName
     *  / Address / City, State Zip). */
    @GetMapping("/reports/Customers/labels")
    public String labels(@RequestParam(required = false) String criteria,
                         @RequestParam(required = false) String from,
                         @RequestParam(required = false) String to,
                         @RequestParam(required = false) String customer,
                         @RequestParam(required = false) String source,
                         @RequestParam(required = false) String type,
                         Model model) {
        CustomerReportSelectorService.Criteria parsed =
                parseCriteria(criteria, from, to, customer, source, type);
        List<Map<String, Object>> rows = selector.population(parsed);
        model.addAttribute("title", "Mailing Labels");
        model.addAttribute("exitHref", "/reports/Customers");
        model.addAttribute("rows", rows);
        model.addAttribute("criteriaLabel", criteriaLabel(parsed));
        model.addAttribute("printedOn", ReportService.printedOn());
        return "internal/pages/reports/customer-labels";
    }

    /** Postcards output: the staged population as postcard blocks with
     *  the shop return-address block (legacy tblMCI SetupID 1 feed)
     *  and the legacy "Place Postage" line; Avery 5389/4167 type. */
    @GetMapping("/reports/Customers/postcards")
    public String postcards(@RequestParam(required = false) String criteria,
                            @RequestParam(required = false) String from,
                            @RequestParam(required = false) String to,
                            @RequestParam(required = false) String customer,
                            @RequestParam(required = false) String source,
                            @RequestParam(required = false) String type,
                            @RequestParam(required = false) String postType,
                            Model model) {
        CustomerReportSelectorService.Criteria parsed =
                parseCriteria(criteria, from, to, customer, source, type);
        CustomerReportSelectorService.Output output =
                parseOutput("postcards", postType, null, null);
        List<Map<String, Object>> rows = selector.population(parsed);
        model.addAttribute("title", "Postcards");
        model.addAttribute("exitHref", "/reports/Customers");
        model.addAttribute("rows", rows);
        model.addAttribute("shop", selector.shopIdentity());
        model.addAttribute("postType", output.postType());
        model.addAttribute("postTypeLabel",
                "Avery " + output.postType());
        model.addAttribute("criteriaLabel", criteriaLabel(parsed));
        model.addAttribute("printedOn", ReportService.printedOn());
        return "internal/pages/reports/customer-postcards";
    }

    /** Data File output: the staged population serialized in the
     *  legacy cboFileType format under the legacy File Name. */
    @GetMapping("/reports/Customers/datafile")
    public ResponseEntity<String> dataFile(
            @RequestParam(required = false) String criteria,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String customer,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String fileType,
            @RequestParam(required = false) String fileName) {
        CustomerReportSelectorService.Criteria parsed =
                parseCriteria(criteria, from, to, customer, source, type);
        CustomerReportSelectorService.Output output =
                parseOutput("datafile", null, fileType, fileName);
        CustomerReportSelectorService.DataFile file =
                selector.dataFile(parsed, output);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment;"
                        + " filename=\"" + file.fileName() + "\"")
                .header(HttpHeaders.CONTENT_TYPE, file.contentType())
                .body(file.body());
    }

    /** Human-readable criteria line for the output sheets (legacy
     *  radio labels + typed values). */
    static String criteriaLabel(CustomerReportSelectorService.Criteria c) {
        return switch (c.kind()) {
            case "complete" -> "Complete Customer List";
            case "history" -> "Customer History: " + c.customer();
            case "notseen" -> "Customer Not Seen Between " + c.from()
                    + " And " + c.to();
            case "seen" -> "Customer Seen Between " + c.from()
                    + " And " + c.to();
            case "new" -> "New Customers Between " + c.from()
                    + " And " + c.to();
            case "source" -> "Customer Source of " + c.source();
            default -> "Customer Type Of " + c.type();
        };
    }

    static CustomerReportSelectorService.Criteria parseCriteria(
            String criteria, String from, String to, String customer,
            String source, String type) {
        return new CustomerReportSelectorService.Criteria(
                Boundary.requiredText(criteria, "criteria"),
                Boundary.date(from, "from"),
                Boundary.date(to, "to"),
                Boundary.text(customer),
                Boundary.text(source),
                Boundary.text(type));
    }

    static CustomerReportSelectorService.Output parseOutput(
            String output, String postType, String fileType,
            String fileName) {
        String kind = Boundary.requiredText(output, "output");
        // Legacy defaults: the postcard combo leads with Avery 5389;
        // the data-file export defaults to Comma Delimited.
        String pt = postType == null || postType.isBlank()
                ? "5389" : postType.trim();
        String ft = fileType == null || fileType.isBlank()
                ? "csv" : fileType.trim();
        return new CustomerReportSelectorService.Output(kind, pt, ft,
                Boundary.text(fileName));
    }

    private static void carry(UriComponentsBuilder url, String key,
                              Object value) {
        if (value == null || value.toString().isBlank()) {
            return;
        }
        url.queryParam(key, value.toString());
    }
}
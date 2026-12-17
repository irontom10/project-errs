package net.errs.internal.system;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import net.errs.common.security.DbUserDetailsService.AuthUser;
import net.errs.engine.EngineAudit;
import net.errs.engine.ErrsException;
import net.errs.common.web.ShopContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Legacy system/interchange pages (round 8 lane):
 *
 * <ul>
 *   <li>frmQBExport — System > System Utilities > Data Utilities
 *       Management > Export To QuickBooks (kb/07-vm-lab.md live):
 *       "Please Enter Date Range" Beginning/Ending, "Include
 *       Previously Sent Work Orders?", "Include UnPaid AR Work
 *       Orders?", toolbar EXIT / Create File; the file lands as
 *       QBExport.iif and the "Data Sent to QuickBooks" report
 *       (rptSentToQB) lists the sent WOs.</li>
 *   <li>frmQBUnckeck — System > System Utilities > Utilities Programs
 *       > Un-Check Quick Books Export: the same date-range block
 *       without the checkboxes (corpus 85436).</li>
 *   <li>frmPeachExport / frmPAWExport / frmPAWDisconnect — Export to
 *       Peachtree: the same selection with the SentToPeach flag; the
 *       live PAWData.mdb transport stays BLOCKED (kb/07:186, corpus
 *       79428) and the local equivalent is the download + listing.</li>
 * </ul>
 */
@Controller
public class InterchangePageController {

    private final InterchangeExportService exports;
    private final SystemService system;
    private final ShopContext shop;

    public InterchangePageController(InterchangeExportService exports,
                                     SystemService system,
                                     ShopContext shop) {
        this.exports = exports;
        this.system = system;
        this.shop = shop;
    }

    // ---- frmQBExport -------------------------------------------------

    @GetMapping("/system/qb-export")
    public String qbExport(@RequestParam(required = false) String begin,
                           @RequestParam(required = false) String end,
                           Model model) {
        return exportPage(model, InterchangeExportService.QB, begin, end);
    }

    @PostMapping("/system/qb-export")
    public String runQbExport(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam(required = false) String begin,
            @RequestParam(required = false) String end,
            @RequestParam(name = "chkIncPrev", required = false)
                    String chkIncPrev,
            @RequestParam(name = "chkUnAr", required = false)
                    String chkUnAr) {
        return runExport(user, InterchangeExportService.QB, begin, end,
                chkIncPrev, chkUnAr);
    }

    @GetMapping("/system/qb-export/file")
    public ResponseEntity<Resource> qbFile(@RequestParam("name")
                                           String name) {
        return download(name);
    }

    // ---- frmQBUnckeck -------------------------------------------------

    @GetMapping("/system/qb-uncheck")
    public String uncheck(@RequestParam(required = false) String begin,
                          @RequestParam(required = false) String end,
                          Model model) {
        model.addAttribute("title", "Un-Check Quick Books Export");
        model.addAttribute("shop", system.shopSettings());
        model.addAttribute("begin", begin == null ? LocalDate.now()
                : parse(begin));
        model.addAttribute("end", end == null ? LocalDate.now()
                : parse(end));
        return "internal/pages/system/qb-uncheck";
    }

    @PostMapping("/system/qb-uncheck")
    public String runUncheck(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam(required = false) String begin,
            @RequestParam(required = false) String end) {
        long userId = user == null ? 0 : user.userId();
        bindActor(userId, "POST", "/system/qb-uncheck");
        int n = exports.undo(InterchangeExportService.QB,
                begin == null ? null : parse(begin),
                end == null ? null : parse(end), userId);
        return "redirect:/system/qb-uncheck?unchecked=" + n;
    }

    // ---- frmPeachExport / frmPAWExport --------------------------------

    @GetMapping("/system/peach-export")
    public String peachExport(@RequestParam(required = false) String begin,
                              @RequestParam(required = false) String end,
                              Model model) {
        return exportPage(model, InterchangeExportService.PEACH, begin,
                end);
    }

    @PostMapping("/system/peach-export")
    public String runPeachExport(
            @AuthenticationPrincipal AuthUser user,
            @RequestParam(required = false) String begin,
            @RequestParam(required = false) String end,
            @RequestParam(name = "chkIncPrev", required = false)
                    String chkIncPrev,
            @RequestParam(name = "chkUnAr", required = false)
                    String chkUnAr) {
        return runExport(user, InterchangeExportService.PEACH, begin, end,
                chkIncPrev, chkUnAr);
    }

    @GetMapping("/system/peach-export/file")
    public ResponseEntity<Resource> peachFile(@RequestParam("name")
                                              String name) {
        return download(name);
    }

    // ---- shared ---------------------------------------------------------

    private String exportPage(Model model, String systemCode,
                              String begin, String end) {
        boolean qb = InterchangeExportService.QB.equals(systemCode);
        model.addAttribute("title", qb ? "Export To QuickBooks"
                : "Export to Peachtree");
        model.addAttribute("shop", system.shopSettings());
        model.addAttribute("system", systemCode);
        model.addAttribute("begin",
                begin == null ? LocalDate.now() : parse(begin));
        model.addAttribute("end",
                end == null ? LocalDate.now() : parse(end));
        model.addAttribute("sent", exports.sentRows(systemCode));
        model.addAttribute("recent", recentFiles(systemCode));
        return "internal/pages/system/qb-export";
    }

    private String runExport(AuthUser user, String systemCode,
                             String begin, String end, String chkIncPrev,
                             String chkUnAr) {
        long userId = user == null ? 0 : user.userId();
        bindActor(userId, "POST", "/system/" + systemCode + "-export");
        InterchangeExportService.ExportOutcome outcome;
        try {
            outcome = exports.export(systemCode,
                    begin == null ? null : parse(begin),
                    end == null ? null : parse(end),
                    chkIncPrev != null, chkUnAr != null, userId);
        } catch (java.io.IOException e) {
            throw new ErrsException.State(
                    "The export file could not be written: "
                    + e.getMessage());
        }
        return "redirect:/system/" + systemCode + "-export?exported="
                + outcome.exported() + "&skipped="
                + outcome.skippedWithoutJournal() + "&file="
                + outcome.fileName();
    }

    private void bindActor(long userId, String method, String path) {
        EngineAudit.bind(new EngineAudit.Actor(shop.shopId(), userId,
                method, path));
    }

    /** Recent interchange files of one system, newest first (cap 20).
     *  The service owns the exports directory and validates names. */
    private List<String> recentFiles(String systemCode) {
        return exports.recentFiles(systemCode);
    }

    private ResponseEntity<Resource> download(String name) {
        Path file = exports.exportFile(name);
        boolean iif = name.endsWith(".iif");
        MediaType type = iif ? MediaType.APPLICATION_OCTET_STREAM
                : MediaType.TEXT_PLAIN;
        byte[] body;
        try {
            body = Files.readAllBytes(file);
        } catch (java.io.IOException e) {
            throw new ErrsException.State(
                    "Export file could not be read: " + name);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(name, StandardCharsets.UTF_8)
                                .build().toString())
                .contentType(type)
                .body(new ByteArrayResource(body));
    }

    private static LocalDate parse(String value) {
        try {
            return LocalDate.parse(value);
        } catch (java.time.format.DateTimeParseException e) {
            throw new ErrsException.Validation(
                    "Enter a valid date for the range boxes.");
        }
    }
}
package net.errs.internal.accounting;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import net.errs.common.engine.EngineHolder;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.engine.ar.ArService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Accounting Detail pages: AR, aging, statements, GL, chart of
 *  accounts, trial balance, daily closing. Mutations go through the
 *  engine ArService; AP screens live in the Vendors/AP module. */
@Controller
public class AccountingPageController implements NavMenuContributor {

    private final AccountingService accounting;
    private final EngineHolder engines;

    public AccountingPageController(AccountingService accounting,
                                    EngineHolder engines) {
        this.accounting = accounting;
        this.engines = engines;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Accounting Detail", List.of(
                new NavItem("AR Detail", "/accounting/ar"),
                new NavItem("AR Aging", "/accounting/aging"),
                new NavItem("Customer Statements", "/accounting/statements"),
                new NavItem("GL Transactions", "/accounting/gl"),
                new NavItem("Chart of Accounts", "/accounting/chart"),
                new NavItem("Trial Balance", "/accounting/trial"),
                new NavItem("Daily Closing", "/accounting/closing")));
    }

    @GetMapping("/accounting")
    public String hub(Model model) {
        model.addAttribute("title", "Accounting Detail");
        return "internal/pages/accounting/hub";
    }

    @GetMapping("/accounting/ar")
    public String ar(Model model) {
        model.addAttribute("rows", accounting.arList());
        model.addAttribute("title", "AR Detail");
        return "internal/pages/accounting/ar";
    }

    @GetMapping("/accounting/ar/{customerId}")
    public String arDetail(@PathVariable long customerId, Model model) {
        accounting.arDetail(customerId).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("title", "AR " + customerId);
        return "internal/pages/accounting/ar_detail";
    }

    @PostMapping("/accounting/ar/{customerId}/payment")
    public String postPayment(@PathVariable long customerId,
                              @RequestParam Map<String, String> form) {
        List<ArService.Allocation> allocations = parseAllocations(form);
        engines.engine().ar().postPayment(customerId,
                new java.math.BigDecimal(form.get("amount")),
                form.getOrDefault("method", "CHECK"),
                java.time.LocalDateTime.now(),
                form.get("reference"), allocations);
        return "redirect:/accounting/ar/" + customerId;
    }

    @PostMapping("/accounting/ar/{customerId}/refund")
    public String refund(@PathVariable long customerId,
                         @RequestParam Map<String, String> form) {
        engines.engine().ar().refund(customerId,
                new java.math.BigDecimal(form.get("amount")),
                form.get("reason"));
        return "redirect:/accounting/ar/" + customerId;
    }

    private static List<ArService.Allocation> parseAllocations(
            Map<String, String> form) {
        List<ArService.Allocation> out = new java.util.ArrayList<>();
        String inv = form.get("invoiceId");
        String amount = form.get("allocAmount");
        if (inv != null && !inv.isBlank() && amount != null
                && !amount.isBlank()) {
            out.add(new ArService.Allocation(Long.parseLong(inv.trim()),
                    new java.math.BigDecimal(amount.trim())));
        }
        return out;
    }

    @GetMapping("/accounting/aging")
    public String aging(Model model) {
        model.addAttribute("rows", accounting.aging());
        model.addAttribute("title", "AR Aging");
        return "internal/pages/accounting/aging";
    }

    @GetMapping("/accounting/statements")
    public String statements(Model model) {
        model.addAttribute("rows", accounting.arList());
        model.addAttribute("title", "Customer Statements");
        return "internal/pages/accounting/statements";
    }

    @GetMapping("/accounting/statement/{customerId}")
    public String statement(@PathVariable long customerId, Model model) {
        accounting.statement(customerId).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("title", "Statement " + customerId);
        return "internal/pages/accounting/statement";
    }

    @GetMapping("/accounting/gl")
    public String gl(@RequestParam(required = false) String from,
                     @RequestParam(required = false) String to,
                     Model model) {
        model.addAttribute("rows",
                accounting.glEntries(from, to, null));
        model.addAttribute("from", from == null ? "" : from);
        model.addAttribute("to", to == null ? "" : to);
        model.addAttribute("title", "GL Transactions");
        return "internal/pages/accounting/gl";
    }

    @GetMapping("/accounting/gl/{entryId}")
    public String glEntry(@PathVariable long entryId, Model model) {
        accounting.glEntry(entryId).forEach(
                (k, v) -> model.addAttribute(k, v));
        model.addAttribute("title", "GL Entry " + entryId);
        return "internal/pages/accounting/gl_entry";
    }

    @GetMapping("/accounting/chart")
    public String chart(Model model) {
        model.addAttribute("rows", accounting.chart());
        model.addAttribute("title", "Chart of Accounts");
        return "internal/pages/accounting/chart";
    }

    @GetMapping("/accounting/trial")
    public String trial(@RequestParam(required = false) String from,
                        @RequestParam(required = false) String to,
                        Model model) {
        model.addAttribute("rows",
                accounting.trialBalance(from, to));
        model.addAttribute("from", from == null ? "" : from);
        model.addAttribute("to", to == null ? "" : to);
        model.addAttribute("title", "Trial Balance");
        return "internal/pages/accounting/trial";
    }

    @GetMapping("/accounting/closing")
    public String closing(@RequestParam(required = false) String date,
                          Model model) {
        if (date != null && !date.isBlank()) {
            accounting.closing(LocalDate.parse(date)).forEach(
                (k, v) -> model.addAttribute(k, v));
        }
        model.addAttribute("date", date == null ? "" : date);
        model.addAttribute("title", "Daily Closing");
        return "internal/pages/accounting/closing";
    }
}
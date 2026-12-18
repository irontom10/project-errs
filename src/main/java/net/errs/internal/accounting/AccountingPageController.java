package net.errs.internal.accounting;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.engine.ErrsException;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.common.web.ListGrid;
import net.errs.engine.ar.ArService;
import net.errs.internal.util.Boundary;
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
        // legacy Accounting Detail switchboard (kb/07 live): Accounts
        // Receivable / Accounts Payable / General Ledger; AP surfaces
        // live under Accounting Detail in the legacy app (kb/07 AP path),
        // not under Vendors
        return new NavMenu("Accounting Detail", List.of(
                new NavItem("Accounts Receivable", "/accounting/ar"),
                new NavItem("AR Aging", "/accounting/aging"),
                new NavItem("Customer Statements", "/accounting/statements"),
                new NavItem("Accounts Payable", "/ap"),
                new NavItem("AP Payments", "/ap/payments"),
                new NavItem("GL Transactions", "/accounting/gl"),
                new NavItem("GL Adjustments", "/accounting/adjustments"),
                new NavItem("Period Close", "/accounting/close"),
                new NavItem("Chart of Accounts", "/accounting/chart"),
                new NavItem("GL Account Setup", "/accounting/setup"),
                new NavItem("Trial Balance", "/accounting/trial"),
                new NavItem("Daily Closing", "/accounting/closing")));
    }

    @GetMapping("/accounting")
    public String hub(Model model) {
        model.addAttribute("title", "Accounting Detail");
        return "internal/pages/accounting/hub";
    }

    @GetMapping("/accounting/ar")
    public String ar(@RequestParam(required = false) String q,
                     @RequestParam(defaultValue = "1") int page,
                     @RequestParam(defaultValue = "25") int size,
                     @RequestParam Map<String, String> form,
                     Model model) {
        var columns = accounting.customerColumns();
        // Jesse Dec 17: the AR list opens sorted by price highest
        // first — the shop floor works the biggest receivables first.
        var result = accounting.customerGridPage(q, page, size, form,
                "balance:desc");
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                ListGrid.sort(form, columns, "balance:desc"));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "AR Detail");
        return "internal/pages/accounting/ar";
    }

    @GetMapping("/accounting/ar/{customerId}")
    public String arDetail(@PathVariable long customerId,
                           @RequestParam(defaultValue = "1") int page,
                           @RequestParam(defaultValue = "10") int size,
                           @RequestParam Map<String, String> form,
                           Model model) {
        accounting.arDetail(customerId).forEach(
                (k, v) -> model.addAttribute(k, v));
        // Payment history is a shared ListGrid page (column filters,
        // sort, pager) — newest first by default, like the AP grid.
        var payColumns = AccountingService.arPaymentColumns();
        var payResult =
                accounting.arPaymentPage(customerId, page, size, form);
        model.addAttribute("payRows", payResult.items());
        model.addAttribute("payPagination", payResult);
        model.addAttribute("payColumns", payColumns);
        model.addAttribute("paySort",
                ListGrid.sort(AccountingService.defaultSort(
                        form, "received:desc"), payColumns, "received"));
        model.addAttribute("payForm", form);
        model.addAttribute("title", "AR " + customerId);
        return "internal/pages/accounting/ar_detail";
    }

    /** Legacy frmARPayMult: one payment allocated across multiple
     *  invoices (repeated invoiceId/allocAmount form fields). The
     *  reference is the engine's idempotency key, unique per
     *  (shop, reference): a blank check number would collide with the
     *  previous blank one (Duplicate), so require it at the boundary —
     *  cash payments without a check number enter a receipt number. */
    @PostMapping("/accounting/ar/{customerId}/payment")
    public String postPayment(@PathVariable long customerId,
                              @RequestParam Map<String, String> form,
                              @RequestParam(name = "invoiceId",
                                      required = false)
                                      List<String> invoiceIds,
                              @RequestParam(name = "allocAmount",
                                      required = false)
                                      List<String> allocAmounts) {
        // QA F4 (fx-probe-accounting-writes): DECIMAL(19,2) money
        // columns — over-width must be a labelled 400, never a MySQL
        // 1264 Invariant 500.
        BigDecimal amount = AccountingService.amount(form.get("amount"),
                "amount");
        String reference = Boundary.text(form.get("reference"));
        if (reference == null) {
            throw new ErrsException.Validation(
                    "check number required (receipt reference, unique"
                    + " per shop; cash payments need a receipt number)");
        }
        String method = Boundary.text(form.get("method"));
        if (method == null) {
            method = "CHECK";
        }
        List<ArService.Allocation> allocations = new ArrayList<>();
        if (invoiceIds != null) {
            for (int i = 0; i < invoiceIds.size(); i++) {
                String inv = invoiceIds.get(i);
                // Legacy frmARPayMult shapes may post invoice ids with
                // fewer (or zero) paired allocation amounts; an id
                // without an amount simply posts no allocation.
                String amt = allocAmounts != null && i < allocAmounts.size()
                        ? allocAmounts.get(i) : "";
                if (Boundary.text(inv) != null && Boundary.text(amt) != null) {
                    allocations.add(new ArService.Allocation(
                            Boundary.id(inv, "invoiceId"),
                            AccountingService.amount(amt, "allocAmount")));
                }
            }
        }
        LocalDateTime paidAt =
                Boundary.dateTime(form.get("datePaid"), "datePaid");
        if (paidAt == null) {
            paidAt = LocalDateTime.now();
        }
        engines.engine().ar().postPayment(customerId, amount, method,
                paidAt, reference, allocations);
        return "redirect:/accounting/ar/" + customerId;
    }

    @PostMapping("/accounting/ar/{customerId}/refund")
    public String refund(@PathVariable long customerId,
                         @RequestParam Map<String, String> form) {
        BigDecimal amount = Boundary.money(form.get("amount"), "amount");
        engines.engine().ar().refund(customerId, amount, form.get("reason"));
        return "redirect:/accounting/ar/" + customerId;
    }

    @GetMapping("/accounting/aging")
    public String aging(@RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "25") int size,
                        @RequestParam Map<String, String> form,
                        Model model) {
        var columns = AccountingService.agingColumns();
        var result = accounting.agingGridPage(page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                ListGrid.sort(form, columns, "customer"));
        model.addAttribute("form", form);
        model.addAttribute("title", "AR Aging");
        return "internal/pages/accounting/aging";
    }

    @GetMapping("/accounting/statements")
    public String statements(@RequestParam(defaultValue = "1") int page,
                             @RequestParam(defaultValue = "25") int size,
                             @RequestParam Map<String, String> form,
                             Model model) {
        // legacy had no search box; the name column filter and the
        // shared grid filters cover the lookup
        var columns = accounting.customerColumns();
        var result = accounting.customerGridPage(null, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                ListGrid.sort(form, columns, "name"));
        model.addAttribute("form", form);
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
                     @RequestParam(defaultValue = "1") int page,
                     @RequestParam(defaultValue = "25") int size,
                     @RequestParam Map<String, String> form,
                     Model model) {
        // inclusive [from, to] over the DATE entry_date; malformed
        // input is a validation error, not a silent empty range
        LocalDate fd = Boundary.date(from, "from");
        LocalDate td = Boundary.date(to, "to");
        var columns = AccountingService.glColumns();
        var result = accounting.glGridPage(fd, td, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                ListGrid.sort(form, columns, "date"));
        model.addAttribute("form", form);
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
    public String chart(@RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "25") int size,
                        @RequestParam Map<String, String> form,
                        Model model) {
        var columns = AccountingService.chartColumns();
        var result = accounting.chartGridPage(page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                ListGrid.sort(form, columns, "code"));
        model.addAttribute("form", form);
        model.addAttribute("title", "Chart of Accounts");
        return "internal/pages/accounting/chart";
    }

    @GetMapping("/accounting/chart/new")
    public String chartNew(Model model) {
        model.addAttribute("account", null);
        model.addAttribute("parents", accounting.parentOptions());
        model.addAttribute("types", AccountingService.ACCOUNT_TYPES);
        model.addAttribute("title", "Chart of Accounts Edit");
        return "internal/pages/accounting/chart-form";
    }

    @GetMapping("/accounting/chart/{id}/edit")
    public String chartEdit(@PathVariable long id, Model model) {
        var account = accounting.accountForEdit(id);
        if (account == null) {
            throw new ErrsException.NotFound("account " + id
                    + " is not in the served shop");
        }
        model.addAttribute("account", account);
        model.addAttribute("parents", accounting.parentOptions());
        model.addAttribute("types", AccountingService.ACCOUNT_TYPES);
        model.addAttribute("title", "Chart of Accounts Edit");
        return "internal/pages/accounting/chart-form";
    }

    @PostMapping("/accounting/chart")
    public String chartSave(@RequestParam(required = false) Long id,
                            @RequestParam String code,
                            @RequestParam String name,
                            @RequestParam String type,
                            @RequestParam(required = false) Long parentId,
                            @RequestParam(required = false) String active) {
        // Legacy default is active: absent (API-style) means active;
        // the form pairs the checkbox with a trailing hidden "off"
        // (checkbox first, hidden second) so unchecked submits "off".
        accounting.saveAccount(id, code, name, type, parentId,
                active == null || "on".equals(active));
        return "redirect:/accounting/chart";
    }

    // ---- Work Order GL Account Setup (legacy frmMCIAcct) ----

    @GetMapping("/accounting/setup")
    public String setup(Model model) {
        model.addAttribute("rows", accounting.setupRows());
        model.addAttribute("parents", accounting.parentOptions());
        model.addAttribute("title", "Work Order GL Account Setup");
        return "internal/pages/accounting/setup";
    }

    @PostMapping("/accounting/setup")
    public String setupSave(@RequestParam Map<String, String> form) {
        // Form field names are the slot names (slot.<slot>); strip the
        // prefix and hand the slot->code map to the service.
        Map<String, String> codes = new java.util.LinkedHashMap<>();
        for (var e : form.entrySet()) {
            if (e.getKey().startsWith("slot.")) {
                codes.put(e.getKey().substring("slot.".length()),
                        e.getValue());
            }
        }
        accounting.saveSetup(codes);
        return "redirect:/accounting/setup";
    }

    // ---- GL Adjustments (legacy frmGLzGLAdjustments) ----

    @GetMapping("/accounting/adjustments")
    public String adjustForm(Model model) {
        model.addAttribute("parents", accounting.parentOptions());
        model.addAttribute("title", "GL Adjustments");
        return "internal/pages/accounting/gl-adjust";
    }

    @PostMapping("/accounting/adjustments")
    public String adjustPost(@RequestParam String date,
                             @RequestParam String reason,
                             @RequestParam(required = false)
                             List<String> acct,
                             @RequestParam(required = false)
                             List<String> debit,
                             @RequestParam(required = false)
                             List<String> credit,
                             @RequestParam(required = false)
                             List<String> desc) {
        // Each rendered row contributes acct[i]/debit[i]/credit[i]/
        // desc[i] in DOM order; rows with no account are ignored.
        List<AccountingService.AdjustmentLine> lines = new ArrayList<>();
        if (acct != null) {
            for (int i = 0; i < acct.size(); i++) {
                String a = acct.get(i) == null ? "" : acct.get(i).trim();
                if (a.isEmpty()) {
                    continue;
                }
                String d = pick(debit, i);
                String c = pick(credit, i);
                boolean isDebit;
                BigDecimal amount;
                if (!d.isEmpty() && !c.isEmpty()) {
                    throw new ErrsException.Validation(
                            "a line cannot carry both a debit and a"
                            + " credit");
                } else if (!d.isEmpty()) {
                    isDebit = true;
                    amount = Boundary.money(d, "debit");
                } else if (!c.isEmpty()) {
                    isDebit = false;
                    amount = Boundary.money(c, "credit");
                } else {
                    throw new ErrsException.Validation(
                            "a line requires an amount");
                }
                lines.add(new AccountingService.AdjustmentLine(
                        Boundary.id(a, "account"), amount, isDebit,
                        pick(desc, i)));
            }
        }
        long id = accounting.postAdjustment(
                Boundary.date(date, "date"), reason, lines);
        return "redirect:/accounting/gl/" + id;
    }

    private static String pick(List<String> values, int i) {
        return values != null && i < values.size() && values.get(i) != null
                ? values.get(i).trim() : "";
    }

    // ---- Period Close (legacy frmGLyGeneralLedgerCloseDialog) ----

    @GetMapping("/accounting/close")
    public String closeForm(Model model) {
        model.addAttribute("equityAccounts", accounting.equityOptions());
        model.addAttribute("title", "Period Close");
        return "internal/pages/accounting/close-period";
    }

    @PostMapping("/accounting/close")
    public String closePost(@RequestParam String from,
                            @RequestParam String to,
                            @RequestParam String equityAccount) {
        long id = accounting.closePeriod(
                Boundary.date(from, "from"), Boundary.date(to, "to"),
                Boundary.id(equityAccount, "equity account"));
        return "redirect:/accounting/gl/" + id;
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
            accounting.closing(Boundary.date(date, "date")).forEach(
                (k, v) -> model.addAttribute(k, v));
        }
        model.addAttribute("date", date == null ? "" : date);
        model.addAttribute("title", "Daily Closing");
        return "internal/pages/accounting/closing";
    }
}
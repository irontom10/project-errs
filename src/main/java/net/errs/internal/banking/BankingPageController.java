package net.errs.internal.banking;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.engine.ErrsException;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Banking / cash-drawer / check-writer pages (round-8 wave C). The
 *  legacy forms were ORPHANS — no mapped menu path (kb/15-parity-matrix.
 *  md:78-80,103-115,158,162; kb/11-coverage-matrix.md:357-367,476-480),
 *  and the legacy switchboard reached them only through converted
 *  macros whose handlers are broken in this build (kb/08 §9:442; corpus
 *  840-846 "Converted Macro- Check Writer/Bank Accounts"). Jesse's
 *  functional-parity directive reclassifies them, so the surfaces hang
 *  off Accounting Detail (NavRegistry merges contributors sharing a
 *  legacy label) and every legacy form gets a named ERRS route. */
@Controller
public class BankingPageController implements NavMenuContributor {

    private final BankingService banking;

    public BankingPageController(BankingService banking) {
        this.banking = banking;
    }

    @Override
    public NavMenu menu() {
        return new NavMenu("Accounting Detail", List.of(
                new NavItem("Bank Accounts", "/accounting/banking/accounts"),
                new NavItem("Check Register", "/accounting/banking/register"),
                new NavItem("Cash Drawer", "/accounting/banking/drawer"),
                new NavItem("Payroll Pay Types",
                        "/accounting/banking/pay-types")));
    }

    // ------------------------------------------------------------------
    // frmBankAccounts + frmBankSearchDialog + frmBankPrintDialog
    // ------------------------------------------------------------------

    /** frmBankAccounts: the bank-account datasheet. Search mirrors
     *  frmBankSearchDialog (By Account Type / By Bank Account Number /
     *  By Bank Name); the print dialog mirrors frmBankPrintDialog
     *  (Print Current Record / Date Range / All + titles). */
    @GetMapping("/accounting/banking/accounts")
    public String accounts(
            @RequestParam(name = "searchType", required = false)
                    String searchType,
            @RequestParam(name = "searchText", required = false)
                    String searchText,
            Model model) {
        model.addAttribute("rows",
                banking.bankAccounts(searchType, searchText));
        model.addAttribute("types", banking.bankAccountTypes());
        model.addAttribute("searchType",
                searchType == null ? "" : searchType);
        model.addAttribute("searchText",
                searchText == null ? "" : searchText);
        model.addAttribute("searchTypes", BankingService.BANK_SEARCH_TYPES);
        model.addAttribute("printModes", BankingService.BANK_PRINT_MODES);
        model.addAttribute("title", "Bank Accounts");
        return "internal/pages/banking/accounts";
    }

    @GetMapping("/accounting/banking/accounts/new")
    public String newAccount(Model model) {
        return accountForm(model, null, new LinkedHashMap<>());
    }

    @GetMapping("/accounting/banking/accounts/{id}")
    public String editAccount(@PathVariable long id, Model model) {
        BankingService.BankAccount account = banking.bankAccount(id);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("accountNumber", account.accountNumber());
        values.put("accountType", n(account.accountType()));
        values.put("bankName", account.bankName());
        values.put("abaNumber", n(account.abaNumber()));
        values.put("street", n(account.street()));
        values.put("suite", n(account.suite()));
        values.put("city", n(account.city()));
        values.put("stateProvince", n(account.stateProvince()));
        values.put("zipPostalCode", n(account.zipPostalCode()));
        values.put("country", n(account.country()));
        values.put("contactName", n(account.contactName()));
        values.put("phoneNumber", n(account.phoneNumber()));
        values.put("faxNumber", n(account.faxNumber()));
        values.put("startingCheckNumber", account.startingCheckNumber()
                == null ? "" : String.valueOf(account.startingCheckNumber()));
        values.put("lastStatementDate", account.lastStatementDate()
                == null ? "" : account.lastStatementDate().toString());
        values.put("lastStatementBalance", account.lastStatementBalance()
                == null ? "" : account.lastStatementBalance().toPlainString());
        return accountForm(model, id, values);
    }

    private String accountForm(Model model, Long id,
            Map<String, String> values) {
        model.addAttribute("id", id);
        model.addAttribute("values", values);
        model.addAttribute("types", banking.bankAccountTypes());
        model.addAttribute("title",
                id == null ? "New Bank Account" : "Bank Account");
        return "internal/pages/banking/account-form";
    }

    @PostMapping("/accounting/banking/accounts")
    public String saveAccount(@RequestParam Map<String, String> form) {
        banking.saveBankAccount(form, null);
        return "redirect:/accounting/banking/accounts";
    }

    @PostMapping("/accounting/banking/accounts/{id}")
    public String updateAccount(@PathVariable long id,
            @RequestParam Map<String, String> form) {
        banking.saveBankAccount(form, id);
        return "redirect:/accounting/banking/accounts";
    }

    @PostMapping("/accounting/banking/accounts/{id}/delete")
    public String deleteAccount(@PathVariable long id) {
        banking.deleteBankAccount(id);
        return "redirect:/accounting/banking/accounts";
    }

    @PostMapping("/accounting/banking/accounts/types")
    public String saveType(@RequestParam Map<String, String> form) {
        banking.saveBankAccountType(form.get("typeName"));
        return "redirect:/accounting/banking/accounts";
    }

    @PostMapping("/accounting/banking/accounts/types/delete")
    public String deleteType(@RequestParam Map<String, String> form) {
        banking.deleteBankAccountType(form.get("typeName"));
        return "redirect:/accounting/banking/accounts";
    }

    /** frmBankPrintDialog output: account listing with optional titles
     *  (First Title / Second Title) over the print-mode domain. */
    @GetMapping("/accounting/banking/print/accounts")
    public String printAccounts(
            @RequestParam(name = "mode", required = false) String mode,
            @RequestParam(name = "id", required = false) Long id,
            @RequestParam(name = "title1", required = false) String title1,
            @RequestParam(name = "title2", required = false) String title2,
            Model model) {
        String printMode = mode == null ? "all" : mode;
        if (!BankingService.BANK_PRINT_MODES.contains(printMode)) {
            throw new ErrsException.Validation(
                    "print mode must be one of "
                    + BankingService.BANK_PRINT_MODES);
        }
        List<BankingService.BankAccount> rows;
        if ("current".equals(printMode)) {
            if (id == null) {
                throw new ErrsException.Validation(
                        "print current record requires an account");
            }
            rows = List.of(banking.bankAccount(id));
        } else {
            rows = banking.bankAccounts(null, null);
        }
        model.addAttribute("rows", rows);
        model.addAttribute("mode", printMode);
        model.addAttribute("title1", title1 == null ? "" : title1);
        model.addAttribute("title2", title2 == null ? "" : title2);
        model.addAttribute("shop", banking.shopId());
        model.addAttribute("title", "Bank Accounts");
        return "internal/pages/banking/print-accounts";
    }

    // ------------------------------------------------------------------
    // frmCheckWriter + frmCheckRegister + frmCheckSearchDialog +
    //  frmCheckPrintDialog + frmCWStubDetail
    // ------------------------------------------------------------------

    /** frmCheckWriter with the embedded zCheck Register
     *  (frmCheckRegister): the register listing with the legacy running
     *  Balance, the Uncleared Only / All Transactions toggle and the
     *  frmCheckSearchDialog search domain. */
    @GetMapping("/accounting/banking/register")
    public String register(
            @RequestParam(name = "account", required = false) Long account,
            @RequestParam(name = "view", required = false) String view,
            @RequestParam(name = "searchType", required = false)
                    String searchType,
            @RequestParam(name = "searchText", required = false)
                    String searchText,
            Model model) {
        Long accountId = account != null ? account
                : banking.defaultBankAccountId();
        model.addAttribute("accounts", banking.bankAccounts(null, null));
        model.addAttribute("account", accountId);
        model.addAttribute("searchTypes", BankingService.SEARCH_TYPES);
        model.addAttribute("searchType",
                searchType == null ? "" : searchType);
        model.addAttribute("searchText",
                searchText == null ? "" : searchText);
        model.addAttribute("payees", banking.payees());
        model.addAttribute("transTypes", BankingService.TRANS_TYPES);
        model.addAttribute("prefs", banking.writerPrefs());
        model.addAttribute("unclearedOnly", "uncleared".equals(view));
        if (accountId == null) {
            model.addAttribute("rows", List.of());
            model.addAttribute("nextCheckNumber", null);
            model.addAttribute("title", "Check Writer");
            return "internal/pages/banking/register";
        }
        model.addAttribute("rows", banking.register(accountId,
                view == null ? "all" : view, searchType, searchText));
        model.addAttribute("nextCheckNumber",
                banking.nextCheckNumber(accountId));
        model.addAttribute("title", "Check Writer");
        return "internal/pages/banking/register";
    }

    @PostMapping("/accounting/banking/register/transactions")
    public String saveTransaction(@RequestParam Map<String, String> form) {
        long id = banking.saveTransaction(form);
        return "redirect:/accounting/banking/register?account="
                + form.get("bankAccountId") + "#t" + id;
    }

    @PostMapping("/accounting/banking/register/transactions/{id}/void")
    public String voidTransaction(@PathVariable long id,
            @RequestParam Map<String, String> form) {
        banking.setVoided(id, !"false".equals(form.get("voided")));
        return "redirect:/accounting/banking/register?account="
                + n(form.get("bankAccountId"));
    }

    @PostMapping("/accounting/banking/register/transactions/{id}/clear")
    public String clearTransaction(@PathVariable long id,
            @RequestParam Map<String, String> form) {
        banking.setCleared(id, !"false".equals(form.get("cleared")));
        return "redirect:/accounting/banking/register?account="
                + n(form.get("bankAccountId"));
    }

    /** Print Marked Checks (frmCheckPrintDialog checkbox path). The
     *  checkboxes share one name: bind EVERY value (MultiValueMap),
     *  never the collapsed single value of Map binding. */
    @PostMapping("/accounting/banking/register/print-marked")
    public String printMarked(
            @RequestParam MultiValueMap<String, String> form) {
        List<Long> ids = new ArrayList<>();
        for (String value : form.getOrDefault("trans", List.of())) {
            ids.add(Boundary.id(value, "trans"));
        }
        banking.markPrinted(ids);
        return "redirect:/accounting/banking/register/print?account="
                + n(firstValues(form).get("bankAccountId"))
                + "&mode=marked";
    }

    /** frmCheckPrintDialog output: current check / check range /
     *  marked checks / register print (all or dates). */
    @GetMapping("/accounting/banking/register/print")
    public String printRegister(
            @RequestParam(name = "account", required = false) Long account,
            @RequestParam(name = "mode", required = false) String mode,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "voucher", required = false)
                    String voucher,
            @RequestParam(name = "stub", required = false) String stub,
            @RequestParam(name = "numbers", required = false)
                    String numbers,
            Model model) {
        Long accountId = account != null ? account
                : banking.defaultBankAccountId();
        if (accountId == null) {
            throw new ErrsException.Validation(
                    "no bank account — create one first");
        }
        String printMode = mode == null ? "register" : mode;
        List<BankingService.CheckTransaction> rows =
                banking.transactions(accountId);
        if ("register".equals(printMode)) {
            // Register Print - All / - Dates
            LocalDate fromDate = Boundary.date(from, "from date");
            LocalDate toDate = Boundary.date(to, "to date");
            if (fromDate != null && toDate != null) {
                Boundary.dateRange(fromDate, toDate);
            }
            rows = rows.stream()
                    .filter(t -> fromDate == null
                            || !t.checkDate().isBefore(fromDate))
                    .filter(t -> toDate == null
                            || !t.checkDate().isAfter(toDate))
                    .toList();
        } else if ("range".equals(printMode)) {
            // Print Check Range (From/To check numbers)
            long fromNumber = parseNumber(from, "from check");
            long toNumber = parseNumber(to, "to check");
            if (toNumber < fromNumber) {
                throw new ErrsException.Validation(
                        "to check number must be equal to or greater"
                        + " than the from check number");
            }
            rows = rows.stream()
                    .filter(t -> "Check".equals(t.transType()))
                    .filter(t -> t.checkNumber() >= fromNumber
                            && t.checkNumber() <= toNumber)
                    .toList();
        } else if ("marked".equals(printMode)) {
            rows = rows.stream()
                    .filter(t -> "Check".equals(t.transType()))
                    .filter(BankingService.CheckTransaction::printed)
                    .toList();
        } else if ("current".equals(printMode)) {
            rows = rows.stream()
                    .filter(t -> t.checkNumber() == parseNumber(
                            numbers, "check number"))
                    .toList();
        } else {
            throw new ErrsException.Validation(
                    "print mode must be register/range/marked/current");
        }
        model.addAttribute("rows", rows);
        model.addAttribute("account",
                banking.bankAccount(accountId));
        model.addAttribute("prefs", banking.writerPrefs());
        model.addAttribute("mode", printMode);
        model.addAttribute("voucher", voucher != null);
        model.addAttribute("stub", stub != null);
        model.addAttribute("shop", banking.shopId());
        model.addAttribute("title", "Print Checks");
        return "internal/pages/banking/print-register";
    }

    /** frmCWStubDetail: the stub's transaction lines. */
    @GetMapping("/accounting/banking/register/transactions/{id}/stub")
    public String stub(@PathVariable long id, Model model) {
        BankingService.CheckTransaction transaction =
                banking.transaction(id);
        model.addAttribute("transaction", transaction);
        model.addAttribute("lines", banking.stubLines(id));
        model.addAttribute("account",
                banking.bankAccount(transaction.bankAccountId()));
        model.addAttribute("title", "Check Stub Details");
        return "internal/pages/banking/stub";
    }

    @PostMapping("/accounting/banking/register/transactions/{id}/stub")
    public String saveStub(@PathVariable long id,
            @RequestParam Map<String, String> form) {
        List<String> lines = new ArrayList<>();
        for (String key : form.keySet()) {
            if (key.startsWith("line")) {
                lines.add(form.get(key));
            }
        }
        banking.saveStubLines(id, lines);
        return "redirect:/accounting/banking/register/transactions/" + id
                + "/stub";
    }

    /** tblCWPreferences letterhead maintenance (check-print identity). */
    @PostMapping("/accounting/banking/prefs")
    public String savePrefs(@RequestParam Map<String, String> form) {
        banking.saveWriterPrefs(form);
        return "redirect:/accounting/banking/register";
    }

    // ------------------------------------------------------------------
    // frmCheckReconciliation + frmCheckRecRegister
    // ------------------------------------------------------------------

    @GetMapping("/accounting/banking/recon")
    public String recon(
            @RequestParam(name = "account", required = false) Long account,
            @RequestParam(name = "bankBalance", required = false)
                    String bankBalance,
            @RequestParam(name = "view", required = false) String view,
            Model model) {
        Long accountId = account != null ? account
                : banking.defaultBankAccountId();
        if (accountId == null) {
            model.addAttribute("accounts", List.of());
            model.addAttribute("account", null);
            model.addAttribute("recon", null);
            model.addAttribute("rows", List.of());
            model.addAttribute("unclearedOnly",
                    !"all".equals(view));
            model.addAttribute("title", "Check Reconciliation");
            return "internal/pages/banking/recon";
        }
        BigDecimal balance = bankBalance == null || bankBalance.isBlank()
                ? null : net.errs.engine.Money.parse(bankBalance);
        BankingService.Recon summary = banking.recon(accountId, balance);
        model.addAttribute("accounts", banking.bankAccounts(null, null));
        model.addAttribute("account", accountId);
        model.addAttribute("recon", summary);
        model.addAttribute("bankBalance",
                balance == null ? "" : balance.toPlainString());
        model.addAttribute("rows", banking.register(accountId,
                "all".equals(view) ? "all" : "uncleared", null, null));
        model.addAttribute("unclearedOnly", !"all".equals(view));
        model.addAttribute("title", "Check Reconciliation");
        return "internal/pages/banking/recon";
    }

    @PostMapping("/accounting/banking/recon/anchor")
    public String saveAnchor(@RequestParam Map<String, String> form) {
        banking.saveStatementAnchor(
                Boundary.id(form.get("bankAccountId"), "bank account"),
                Boundary.date(form.get("lastStatementDate"),
                        "last statement date"),
                Boundary.moneyOrNull(form.get("lastStatementBalance"),
                        "last statement balance"));
        return "redirect:/accounting/banking/recon?account="
                + form.get("bankAccountId");
    }

    // ------------------------------------------------------------------
    // frmDeposit (+ rptDeposit / rptDepositPaySub)
    // ------------------------------------------------------------------

    @GetMapping("/accounting/banking/deposit")
    public String deposit(
            @RequestParam(name = "account", required = false) Long account,
            Model model) {
        Long accountId = account != null ? account
                : banking.defaultBankAccountId();
        model.addAttribute("accounts", banking.bankAccounts(null, null));
        model.addAttribute("account", accountId);
        model.addAttribute("unlinked", banking.unlinkedReceipts());
        model.addAttribute("title", "Deposit");
        return "internal/pages/banking/deposit";
    }

    @PostMapping("/accounting/banking/deposit")
    public String saveDeposit(
            @RequestParam MultiValueMap<String, String> form) {
        // The receipt picker checkboxes share one name: bind EVERY
        // value (MultiValueMap); the service reads scalars only.
        List<Long> payments = new ArrayList<>();
        for (String value : form.getOrDefault("payment", List.of())) {
            payments.add(Boundary.id(value, "payment"));
        }
        long id = banking.saveDeposit(firstValues(form), payments);
        return "redirect:/accounting/banking/deposit/" + id;
    }

    /** Single-value view of a multi-value form binding: repeated
     *  checkbox names collapse to their first value; callers that
     *  need every value read the MultiValueMap directly. */
    private static Map<String, String> firstValues(
            MultiValueMap<String, String> form) {
        Map<String, String> out = new LinkedHashMap<>();
        form.forEach((key, values) -> {
            if (!values.isEmpty()) out.put(key, values.get(0));
        });
        return out;
    }

    /** Deposit detail (rptDeposit "Deposit Detail Information") +
     *  the rptDepositPaySub per-method grouping. */
    @GetMapping("/accounting/banking/deposit/{id}")
    public String depositDetail(@PathVariable long id, Model model) {
        BankingService.CheckTransaction transaction =
                banking.transaction(id);
        model.addAttribute("transaction", transaction);
        model.addAttribute("rows", banking.depositDetail(id));
        model.addAttribute("totals", banking.depositTotalsByMethod(id));
        model.addAttribute("account",
                banking.bankAccount(transaction.bankAccountId()));
        model.addAttribute("title", "Deposit Detail Information");
        return "internal/pages/banking/deposit-detail";
    }

    @GetMapping("/accounting/banking/print/deposit/{id}")
    public String printDeposit(@PathVariable long id, Model model) {
        BankingService.CheckTransaction transaction =
                banking.transaction(id);
        model.addAttribute("transaction", transaction);
        model.addAttribute("rows", banking.depositDetail(id));
        model.addAttribute("totals", banking.depositTotalsByMethod(id));
        model.addAttribute("account",
                banking.bankAccount(transaction.bankAccountId()));
        model.addAttribute("shop", banking.shopId());
        model.addAttribute("title", "Deposit Detail Information");
        return "internal/pages/banking/print-deposit";
    }

    // ------------------------------------------------------------------
    // frmCashBegin / frmCashDate / frmCashDrawToday / frmCashDrawEdit
    // ------------------------------------------------------------------

    /** Cash drawer hub: today's view with the frmCashBegin/
     *  frmCashDrawToday beginning-balance prompt, the frmCashDate
     *  date-range editor (frmCashDrawEdit + Sub datasheet) and the
     *  legacy "Use Cash Draw" preference gate. */
    @GetMapping("/accounting/banking/drawer")
    public String drawer(
            @RequestParam(name = "date", required = false) String date,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            Model model) {
        LocalDate day = date == null || date.isBlank()
                ? LocalDate.now() : Boundary.date(date, "cash date");
        LocalDate fromDate = Boundary.date(from, "from date");
        LocalDate toDate = Boundary.date(to, "to date");
        model.addAttribute("day", day);
        model.addAttribute("drawerDay", banking.drawerDay(day));
        model.addAttribute("totals", banking.drawerTotals(day));
        model.addAttribute("from", from == null ? "" : from);
        model.addAttribute("to", to == null ? "" : to);
        model.addAttribute("range", banking.drawerRange(fromDate, toDate));
        model.addAttribute("useCashDraw", banking.useCashDraw());
        model.addAttribute("title", "Cash Drawer");
        return "internal/pages/banking/drawer";
    }

    /** frmCashBegin "Please enter the beginning balance of the Cash
     *  Drawer." — the day open/close form. */
    @PostMapping("/accounting/banking/drawer/day")
    public String saveDrawerDay(@RequestParam Map<String, String> form) {
        banking.saveDrawerDay(
                Boundary.date(form.get("cashDate"), "cash date"),
                Boundary.moneyOrNull(form.get("beginningBalance"),
                        "beginning balance"));
        return "redirect:/accounting/banking/drawer?date="
                + form.get("cashDate");
    }

    @PostMapping("/accounting/banking/drawer/use-cash-draw")
    public String setUseCashDraw(@RequestParam Map<String, String> form) {
        banking.setUseCashDraw("Yes".equals(form.get("useCashDraw")));
        return "redirect:/accounting/banking/drawer";
    }

    // ------------------------------------------------------------------
    // frmPRPayType / frmPRTypeQuickList / frmPRPayTypeNotInList
    // ------------------------------------------------------------------

    @GetMapping("/accounting/banking/pay-types")
    public String payTypes(Model model) {
        model.addAttribute("rows", banking.payTypes());
        model.addAttribute("accounts",
                banking.payTypes()); // OT pay-type select source
        model.addAttribute("title", "Payroll Pay Types");
        return "internal/pages/banking/pay-types";
    }

    @PostMapping("/accounting/banking/pay-types")
    public String savePayType(@RequestParam Map<String, String> form) {
        banking.savePayType(form, null);
        return "redirect:/accounting/banking/pay-types";
    }

    @PostMapping("/accounting/banking/pay-types/{id}")
    public String updatePayType(@PathVariable long id,
            @RequestParam Map<String, String> form) {
        banking.savePayType(form, id);
        return "redirect:/accounting/banking/pay-types";
    }

    @PostMapping("/accounting/banking/pay-types/{id}/delete")
    public String deletePayType(@PathVariable long id) {
        banking.deletePayType(id);
        return "redirect:/accounting/banking/pay-types";
    }

    /** frmPRTypeQuickList: the double-click quick picker (legacy
     *  lstPRTypes over tblPRPayType PayTypeID/PayDesc/ShortName). */
    @GetMapping("/accounting/banking/pay-types/quick-list")
    public String payTypeQuickList(Model model) {
        model.addAttribute("rows", banking.payTypes());
        model.addAttribute("title", "Pay Roll Type Quick List");
        return "internal/pages/banking/pay-type-quick-list";
    }

    // ------------------------------------------------------------------
    // Cash Drawer Reconciliation print (rptCashDraw)
    // ------------------------------------------------------------------

    @GetMapping("/accounting/banking/print/drawer")
    public String printDrawer(
            @RequestParam(name = "date", required = false) String date,
            Model model) {
        LocalDate day = date == null || date.isBlank()
                ? LocalDate.now() : Boundary.date(date, "cash date");
        model.addAttribute("totals", banking.drawerTotals(day));
        model.addAttribute("shop", banking.shopId());
        model.addAttribute("title", "Cash Drawer Reconciliation");
        return "internal/pages/banking/print-drawer";
    }

    /** Single-check print (rptCheckPrintTop/Bottom/Continuous stock +
     *  the check face: letterhead, Pay to the Order Of, amount in
     *  words (NumWord), ABA/account/check line, voucher + stub). */
    @GetMapping("/accounting/banking/print/check/{id}")
    public String printCheck(@PathVariable long id,
            @RequestParam(name = "stub", required = false) String stub,
            Model model) {
        BankingService.CheckTransaction transaction =
                banking.transaction(id);
        model.addAttribute("transaction", transaction);
        model.addAttribute("account",
                banking.bankAccount(transaction.bankAccountId()));
        model.addAttribute("prefs", banking.writerPrefs());
        model.addAttribute("lines", banking.stubLines(id));
        model.addAttribute("words",
                BankingService.numberToWords(transaction.paymentAmount()));
        model.addAttribute("stub", stub != null);
        model.addAttribute("shop", banking.shopId());
        model.addAttribute("title", "Check");
        return "internal/pages/banking/print-check";
    }

    private static String n(String value) {
        return value == null ? "" : value;
    }

    private static long parseNumber(String value, String field) {
        String text = Boundary.text(value);
        if (text == null) {
            throw new ErrsException.Validation(field + " required");
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + value);
        }
    }
}

package net.errs.internal.accounting;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Payment-terms maintenance pages (legacy frmPaymentTypes /
 *  frmPaymentTypeSub — PARITY-ACCOUNTING HANDOFF, round-8 item 4).
 *  The legacy form is an ORPHAN (kb/15-parity-matrix.md:317: no mapped
 *  menu path), so ERRS hangs it off the WO detail terms select
 *  ("maintain" link) instead of inventing a menu slot. The list feeds
 *  WorkOrderViewService.terms(); the invoice-derived terms stay the
 *  fallback until the shop maintains one. */
@Controller
public class PaymentTypesController {

    private final PaymentTypesService types;

    public PaymentTypesController(PaymentTypesService types) {
        this.types = types;
    }

    @GetMapping("/accounting/payment-types")
    public String list(Model model) {
        model.addAttribute("rows", types.list());
        model.addAttribute("usage", types.usage());
        model.addAttribute("invoiceTerms", types.invoiceTerms());
        model.addAttribute("defaultCode", types.defaultCode());
        model.addAttribute("title", "Payment Types");
        return "internal/pages/accounting/payment-types";
    }

    @PostMapping("/accounting/payment-types")
    public String add(@RequestParam(required = false) String code) {
        types.add(code);
        return "redirect:/accounting/payment-types";
    }

    @PostMapping("/accounting/payment-types/{index}")
    public String rename(@PathVariable int index,
                         @RequestParam(required = false) String code) {
        types.rename(index, code);
        return "redirect:/accounting/payment-types";
    }

    @PostMapping("/accounting/payment-types/{index}/delete")
    public String remove(@PathVariable int index) {
        types.remove(index);
        return "redirect:/accounting/payment-types";
    }
}

package net.errs.internal.ap;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.internal.purchasing.PurchasingService;
import net.errs.internal.vendor.VendorService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Accounts payable pages (legacy Vendors menu): AP detail grid of unpaid
 * bills with age, bill entry through the engine, payment entry with
 * per-bill allocation (frmAPPayMult Apply parity) and payment history.
 */
@Controller
public class ApPageController {

    private final ApModuleService ap;
    private final VendorService vendors;
    private final PurchasingService purchasing;

    public ApPageController(ApModuleService ap, VendorService vendors,
                            PurchasingService purchasing) {
        this.ap = ap;
        this.vendors = vendors;
        this.purchasing = purchasing;
    }

    @GetMapping("/ap")
    public String bills(@RequestParam(required = false) String q,
                        @RequestParam(required = false) String status,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "25") int size,
                        @RequestParam Map<String, String> form,
                        Model model) {
        var columns = ApModuleService.billColumns();
        var result = ap.billsGridPage(q, status, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns,
                        "billDate"));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("status",
                status == null || status.isBlank() ? "open" : status);
        model.addAttribute("title", "AP Detail");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/ap/list";
    }

    // A deep link from a vendor or bill may fall outside the first 500 names.
    private List<Map<String, Object>> vendorOptions(Long selected) {
        var options = new ArrayList<>(vendors.pick(500));
        if (selected != null && options.stream().noneMatch(v -> selected.equals(v.get("id")))) {
            var vendor = vendors.get(selected);
            options.add(0, Map.of("id", vendor.id(), "code",
                    vendor.code() == null ? "" : vendor.code(), "name", vendor.name()));
        }
        return options;
    }

    @GetMapping("/ap/new")
    public String billForm(@RequestParam(required = false) Long vendorId,
                           Model model) {
        model.addAttribute("vendors", vendorOptions(vendorId));
        model.addAttribute("vendorId", vendorId);
        model.addAttribute("purchaseOrders", purchasing.pick());
        model.addAttribute("title", "Enter Vendor Bill");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/ap/billform";
    }

    @PostMapping("/ap/bills")
    public String createBill(@RequestParam Map<String, String> head,
                             @RequestParam(required = false)
                             List<String> linePartNumber,
                             @RequestParam(required = false)
                             List<String> lineDescription,
                             @RequestParam(required = false)
                             List<String> lineQuantity,
                             @RequestParam(required = false)
                             List<String> lineUnitCost) {
        List<ApModuleService.BillLineInput> lines = new ArrayList<>();
        // Drive the row loop by the widest line list: a client may
        // submit any subset of the four row fields (the shared form
        // submits all four, but partial posts must still bind).
        int rowCount = Math.max(size(linePartNumber),
                Math.max(size(lineDescription),
                        Math.max(size(lineQuantity), size(lineUnitCost))));
        for (int i = 0; i < rowCount; i++) {
            String pn = at(linePartNumber, i);
            String desc = at(lineDescription, i);
            String qty = at(lineQuantity, i);
            String cst = at(lineUnitCost, i);
            if (isBlank(pn) && isBlank(desc) && isBlank(qty)
                    && isBlank(cst)) {
                continue;
            }
            Map<String, String> f = new java.util.LinkedHashMap<>();
            f.put("partNumber", pn);
            f.put("description", desc);
            f.put("quantity", qty);
            f.put("unitCost", cst);
            lines.add(ap.lineFromForm(f));
        }
        var result = ap.createBill(
                parseId(head.get("vendorId"), "vendorId"),
                head.get("invoiceNumber"),
                ap.date(head.get("billDate")),
                ap.date(head.get("dueDate")),
                isBlank(head.get("purchaseOrderId"))
                        ? null : parseId(head.get("purchaseOrderId"),
                                "purchaseOrderId"),
                lines);
        return "redirect:/ap/bills/" + result.vendorBillId();
    }

    @GetMapping("/ap/bills/{id}")
    public String billDetail(@PathVariable long id, Model model) {
        var bill = ap.bill(id);
        model.addAttribute("bill", bill);
        // No chrome title here: billdetail.html renders bill.title
        // (invoice-number based) and the layout head is static — a
        // PK-based model title would be a latent identifier leak.
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/ap/billdetail";
    }

    @GetMapping("/ap/payments")
    public String payments(@RequestParam(required = false) String q,
                           @RequestParam(defaultValue = "1") int page,
                           @RequestParam(defaultValue = "25") int size,
                           @RequestParam Map<String, String> form,
                           Model model) {
        var columns = ApModuleService.paymentColumns();
        var result = ap.paymentsGridPage(q, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(
                        ApModuleService.defaultSort(form, "paidAt:desc"),
                        columns, "paidAt"));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "AP Payments");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/ap/payments";
    }

    @GetMapping("/ap/sublets")
    public String sublets(@RequestParam(required = false) String q,
                          @RequestParam(defaultValue = "1") int page,
                          @RequestParam(defaultValue = "25") int size,
                          @RequestParam Map<String, String> form,
                          Model model) {
        var columns = ApModuleService.subletColumns();
        var result = ap.subletsGridPage(q, page, size, form);
        model.addAttribute("rows", result.items());
        model.addAttribute("pagination", result);
        model.addAttribute("columns", columns);
        model.addAttribute("sort",
                net.errs.common.web.ListGrid.sort(form, columns,
                        "woNumber"));
        model.addAttribute("form", form);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("title", "AP Sublets");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/ap/sublets";
    }

    @GetMapping("/ap/payments/new")
    public String payForm(@RequestParam(required = false) Long vendorId,
                          Model model) {
        model.addAttribute("vendors", vendorOptions(vendorId));
        model.addAttribute("vendorId", vendorId);
        if (vendorId != null) {
            model.addAttribute("openBills", ap.openBills(vendorId));
        }
        model.addAttribute("title", "Pay Vendor Bills");
        model.addAttribute("userId", "dev");
        model.addAttribute("shopName", "ERRS");
        return "internal/pages/ap/payform";
    }

    /** Apply = check the bills to pay; amount per bill defaults blank. */
    @PostMapping("/ap/payments")
    public String pay(HttpServletRequest request, Model model) {
        List<ApModuleService.AllocationInput> allocations = new ArrayList<>();
        for (String billId : request.getParameterValues("apply") == null
                ? new String[0] : request.getParameterValues("apply")) {
            allocations.add(ap.allocationFromForm(billId,
                    request.getParameter("amount_" + billId)));
        }
        String amount = request.getParameter("amount");
        ap.pay(new ApModuleService.PaymentInput(
                parseId(require(request, "vendorId"), "vendorId"),
                isBlank(amount) ? null
                        : net.errs.engine.Money.parse(amount),
                request.getParameter("method"),
                ap.dateTime(request.getParameter("paidAt")),
                request.getParameter("reference"),
                allocations));
        return "redirect:/ap/payments";
    }

    private static String require(HttpServletRequest request, String name) {
        String v = request.getParameter(name);
        if (v == null || v.isBlank()) {
            throw new net.errs.engine.ErrsException.Validation(
                    name + " required");
        }
        return v.trim();
    }

    private static long parseId(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new net.errs.engine.ErrsException.Validation(
                    field + " required");
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new net.errs.engine.ErrsException.Validation(
                    field + " must be numeric: " + v);
        }
    }

    private static int size(List<String> list) {
        return list == null ? 0 : list.size();
    }

    private static String at(List<String> list, int i) {
        return list != null && i < list.size() ? list.get(i) : null;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
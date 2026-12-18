package net.errs.internal.estimate;

import java.util.List;
import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.common.nav.NavItem;
import net.errs.common.nav.NavMenu;
import net.errs.common.nav.NavMenuContributor;
import net.errs.engine.ErrsException;
import net.errs.engine.estimate.EstimateService;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Quick Estimates pages (legacy Work Orders/Estimates menu). */
@Controller
public class EstimatePageController implements NavMenuContributor {

    private final EstimateViewService view;
    private final CustomerService customers;
    private final net.errs.internal.workorder.WorkOrderViewService wos;
    private final net.errs.internal.labor.LaborService labor;
    private final EngineHolder engines;
    private final net.errs.internal.canned.CannedJobsService canned;

    private final net.errs.internal.system.RecordNavService recordNav;

    public EstimatePageController(EstimateViewService view,
                                  CustomerService customers,
                                  net.errs.internal.workorder
                                          .WorkOrderViewService wos,
                                  net.errs.internal.labor.LaborService labor,
                                  EngineHolder engines,
                                  net.errs.internal.canned.CannedJobsService canned,
                                  net.errs.internal.system.RecordNavService recordNav) {
        this.recordNav = recordNav;
        this.view = view;
        this.customers = customers;
        this.wos = wos;
        this.labor = labor;
        this.engines = engines;
        this.canned = canned;
    }

    @Override
    public NavMenu menu() {
        // QE items are contributed by the Work Orders/Estimates menu
        // under legacy captions (Add/Open Quick Estimates) — no
        // duplicate registration here
        return new NavMenu("Work Orders/Estimates", List.of());
    }

    @GetMapping("/estimates")
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "50") int size,
                       @RequestParam Map<String,String> form, Model model) {
        net.errs.internal.workorder.OpenTickets.model(model,"estimates",q,form,view.tickets(q,page,size,form));
        return "internal/pages/workorder/open-tickets";
    }

    @PostMapping("/estimates/{id}/delete")
    public String delete(@PathVariable long id) {
        engines.engine().estimates().deleteOpen(id);
        return "redirect:/estimates";
    }

    @GetMapping("/estimates/new")
    public String form(@RequestParam(required = false) String q,
                       @RequestParam(required = false) String customerId,
                       Model model) {
        model.addAttribute("customers",
                wos.customerSearch(q, 50));
        model.addAttribute("q", q == null ? "" : q);
        // legacy frmQESelectVehicle: the QE wizard carries the
        // customer's vehicles once a customer is chosen
        if (customerId != null && !customerId.isBlank()) {
            var customer = customers.get(
                    Boundary.id(customerId, "customerId"));
            model.addAttribute("customerId", customer.id());
            model.addAttribute("customerName", customer.company().isBlank()
                    ? (customer.first() + " " + customer.last()).trim() : customer.company());
            model.addAttribute("vehicles", wos.vehiclesOf(customer.id()));
        }
        model.addAttribute("title", "New Estimate");
        return "internal/pages/estimate/new";
    }

    @PostMapping("/estimates")
    public String create(@RequestParam Map<String, String> form) {
        EstimateService est = engines.engine().estimates();
        String number = form.get("estimateNumber");
        long id = est.createEstimate(
                number == null || number.isBlank() ? view.nextEstimateNumber() : number.trim(),
                Boundary.id(form.get("customerId"), "customerId"),
                Boundary.idOrNull(form.get("assetId"), "assetId"),
                form.get("problem"),
                Boundary.date(form.get("validUntil"), "validUntil"));
        return "redirect:/estimates/" + id;
    }

    @GetMapping("/estimates/{id}")
    public String detail(@PathVariable long id,
                         @RequestParam(required = false) String pq,
                         @RequestParam(required = false) String lq,
                         Model model) {
        view.detail(id).forEach((k, v) -> model.addAttribute(k, v));
        // frmPrevRec parity: Previous/Next record navigation.
        var recNav = recordNav.nav("estimates", id);
        model.addAttribute("recPrev", recNav.prevId());
        model.addAttribute("recNext", recNav.nextId());
        model.addAttribute("recBase", "/estimates");
        model.addAttribute("defaultTaxRate", net.errs.internal.system.ShopPreferences
                .taxFraction(wos.companyPreferences()));
        model.addAttribute("employees", wos.employees());
        // legacy frmQEPartsSearch: full-catalog fragment search for
        // the part datalist (empty = first 20 catalog rows)
        model.addAttribute("parts",
                wos.partSearch(pq == null ? "" : pq.trim(), 50));
        model.addAttribute("pq", pq == null ? "" : pq);
        // legacy frmQELaborTypeQuickList/frmQELaborTypeSearch: the
        // labor-type picker on the QE line form (engine addLine has
        // always accepted laborCodeId — the form never exposed it);
        // lq= is the frmQELaborTypeSearch fragment search (corpus
        // 19856-19990), empty = full catalog
        model.addAttribute("laborCodes", lq == null || lq.isBlank()
                ? labor.allCodes()
                : labor.codeSearch(lq, 50));
        model.addAttribute("lq", lq == null ? "" : lq);
        // legacy frmCannedSelectQE: canned job picker on the QE detail
        model.addAttribute("cannedJobs", canned.list("", 100));
        model.addAttribute("title", "Estimate " + id);
        return "internal/pages/estimate/detail";
    }

    // legacy frmCannedSelectQE: apply a canned job to this estimate
    @PostMapping("/estimates/{id}/canned")
    public String applyCanned(@PathVariable long id,
                              @RequestParam long cannedJobId) {
        canned.copyToEstimate(cannedJobId, id);
        return "redirect:/estimates/" + id;
    }

    @PostMapping("/estimates/{id}/lines")
    public String addLine(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        // legacy frmQEPartsQuickList/frmQEPartsSearch: pick by part
        // number (datalist) — resolved to the catalog id, same pattern
        // as the WO parts form; unresolved numbers stay description
        // lines (legacy tolerated)
        Long partId = blankId(form.get("partId"));
        if (partId == null) {
            partId = wos.resolvePartId(form.get("partNumber"));
        }
        String kind = form.get("kind");
        final Long selectedPart = "part".equals(kind) ? partId : null;
        var engine = engines.engine();
        engine.db().inTx(conn -> {
            var pricing = engine.pricing();
            long customerId = pricing.customerOf("estimate", id);
            Long code = "labor".equals(kind) ? blankId(form.get("laborCodeId")) : null;
            String entered = form.get("unitPrice");
            java.math.BigDecimal price = entered == null || entered.isBlank() ? null
                    : net.errs.engine.Money.parse(entered);
            net.errs.engine.pricing.PricingService.Quote quote = null;
            if (price == null) {
                if ("labor".equals(kind)) quote = pricing.labor(customerId, code);
                else if ("part".equals(kind)) {
                    String cost = form.get("unitCost");
                    quote = pricing.part(customerId, selectedPart,
                            net.errs.common.web.RecordNames.resolveOrInternal(conn,"vendor",
                                    form.get("vendorName"),blankId(form.get("vendorId"))),
                            cost == null || cost.isBlank() ? null : net.errs.engine.Money.parse(cost));
                } else throw new net.errs.engine.ErrsException.Validation("Enter a line price");
                price = quote.price();
            }
            long lineId = engine.estimates().addLine(id, new EstimateService.Line(kind,
                    selectedPart, code, form.get("description"),
                    net.errs.engine.Money.parse(form.get("quantity")), price,
                    Boolean.parseBoolean(form.get("taxable"))));
            if (quote != null) pricing.snapshot("estimate", lineId, quote);
            return null;
        });
        return "redirect:/estimates/" + id;
    }

    @PostMapping("/estimates/{id}/convert")
    public String convert(@PathVariable long id,
                          @RequestParam Map<String, String> form) {
        String number = form.get("woNumber");
        long woId = engines.engine().estimates().convertToWo(id,
                number == null || number.isBlank() ? wos.nextWoNumber() : number.trim(),
                blankId(form.get("employeeId")),
                // QA F9: the tax rate is an edge parse (the API twin
                // already used Boundary.moneyOrNull); a raw
                // BigDecimal constructor leaked NumberFormatException
                // as a 500 — garbage input is a labelled 400.
                Boundary.moneyOrNull(form.get("taxRate"), "taxRate"));
        return "redirect:/workorders/" + woId;
    }

    @GetMapping("/estimates/{id}/print")
    public String print(@PathVariable long id, Model model) {
        view.detail(id).forEach((k, v) -> model.addAttribute(k, v));
        model.addAttribute("documentShop", wos.documentShop());
        model.addAttribute("title", "Estimate Print");
        return "internal/pages/estimate/print";
    }

    private static Long blankId(String s) {
        return Boundary.idOrNull(s, "id");
    }
}
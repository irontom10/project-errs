package net.errs.internal.system;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import net.errs.engine.EngineHolder;
import net.errs.common.web.RecordNames;
import net.errs.engine.Money;
import net.errs.engine.pricing.PricingService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
public class PricingPageController {
    private final EngineHolder engines;
    public PricingPageController(EngineHolder engines) { this.engines = engines; }
    private PricingService pricing() { return engines.engine().pricing(); }

    private static BigDecimal amount(String value) {
        return value == null || value.isBlank() ? null : Money.parse(value);
    }
    private static String text(List<PricingService.Tier> tiers) {
        return tiers.stream().map(t -> t.costFrom().stripTrailingZeros().toPlainString()
                + ", " + t.markupPercent().stripTrailingZeros().toPlainString())
                .collect(Collectors.joining("\n"));
    }
    private static String back(String level, String scope, long subject) {
        return "redirect:/system/pricing?level=" + level + "&scope=" + scope
                + "&subject=" + subject + "&saved";
    }
    @GetMapping("/system/pricing")
    public String settings(@RequestParam(defaultValue="A") String level,
                           @RequestParam(defaultValue="level") String scope,
                           @RequestParam(defaultValue="0") long subject,
                           @RequestParam(required=false) String cost,
                           Model model) {
        var p = pricing();
        model.addAttribute("installed", p.installed());
        model.addAttribute("levels", List.of("A","B","C","D"));
        model.addAttribute("level", PricingService.levelCode(level));
        model.addAttribute("scope", scope);
        model.addAttribute("subject", subject);
        model.addAttribute("subjectLabel", "level".equals(scope) ? "Default price level" :
                engines.engine().readTx(c -> RecordNames.label(c,scope,subject)));
        if (p.installed()) {
            var tiers = p.matrix(level, scope, subject);
            model.addAttribute("settings", p.level(level));
            model.addAttribute("matrix", text(tiers));
            model.addAttribute("cost", cost);
            // QA-8/F15: validate the calculator input at the edge —
            // an invalid cost is a 400 with or without a matrix.
            BigDecimal parsedCost = amount(cost);
            PricingService.validateCost(parsedCost);
            if (parsedCost != null && !tiers.isEmpty())
                model.addAttribute("preview", PricingService.markup(parsedCost, tiers));
        }
        return "internal/pages/system/pricing";
    }

    @GetMapping("/system/pricing/quote")
    public String quote(@RequestParam(required=false) Long customerId,
                        @RequestParam(required=false) String customerName,
                        @RequestParam(required=false) String partNumber,
                        @RequestParam(required=false) Long vendorId,
                        @RequestParam(required=false) String vendorName,
                        @RequestParam(required=false) String cost,
                        @RequestParam(required=false) Long laborCodeId,
                        @RequestParam(required=false) String laborCode,
                        @RequestParam(defaultValue="part") String kind,
                        Model model) {
        var engine = engines.engine();
        var p = pricing();
        return engine.readTx(c -> {
            Long customer = RecordNames.resolveOrInternal(c,"customer",customerName,customerId);
            if (customer == null) throw new net.errs.engine.ErrsException.Validation("Choose a customer");
            var quote = switch (kind) {
                case "part" -> p.partNumber(customer,partNumber,
                        RecordNames.resolveOrInternal(c,"vendor",vendorName,vendorId),amount(cost));
                case "labor" -> p.labor(customer,RecordNames.resolveOrInternal(c,"labor",laborCode,laborCodeId));
                default -> throw new net.errs.engine.ErrsException.Validation("Unknown quote kind");
            };
            model.addAttribute("quote",quote);
            model.addAttribute("customerId",customer);
            model.addAttribute("customerLabel",RecordNames.label(c,"customer",customer));
            model.addAttribute("vendorLabel",quote.vendorId()==null ? "" : RecordNames.label(c,"vendor",quote.vendorId()));
            // The persisted audit source retains keys; the UI names the rule types.
            model.addAttribute("sourceLabel",quote.source().replaceAll("(category|customer) [0-9]+","$1"));
            model.addAttribute("kind",kind);
            return "internal/pages/system/pricing-quote";
        });
    }

    @PostMapping("/system/pricing/level")
    public String level(@RequestParam String level, @RequestParam String mode,
                        @RequestParam(required=false) String laborRate) {
        pricing().saveLevel(level, mode, amount(laborRate));
        return back(level, "level", 0);
    }
    @PostMapping("/system/pricing/matrix")
    public String matrix(@RequestParam String level, @RequestParam String scope,
                         @RequestParam long subject, @RequestParam String matrix) {
        pricing().saveMatrix(level, scope, subject, PricingService.parseMatrix(matrix));
        return back(level, scope, subject);
    }

    @GetMapping("/customers/{id}/pricing")
    public String customer(@PathVariable long id, Model model) {
        var p = pricing();
        model.addAttribute("id", id);
        model.addAttribute("customerLabel", engines.engine().readTx(c -> RecordNames.label(c,"customer",id)));
        model.addAttribute("installed", p.installed());
        model.addAttribute("levels", List.of("A","B","C","D"));
        if (p.installed()) {
            var profile = p.profile(id);
            model.addAttribute("profile", profile);
            model.addAttribute("contracts", p.contracts(id));
            model.addAttribute("matrix", text(p.matrix(profile.partsLevel(), "customer", id)));
        }
        return "internal/pages/customer/pricing";
    }

    @PostMapping("/customers/{id}/pricing")
    public String profile(@PathVariable long id, @RequestParam String laborLevel,
                          @RequestParam String partsLevel,
                          @RequestParam(required=false) String negotiatedRate) {
        pricing().saveProfile(id, laborLevel, partsLevel, amount(negotiatedRate));
        return "redirect:/customers/" + id + "/pricing?saved";
    }

    @PostMapping("/customers/{id}/pricing/matrix")
    public String customerMatrix(@PathVariable long id, @RequestParam String level,
                                 @RequestParam String matrix) {
        pricing().saveMatrix(level, "customer", id, PricingService.parseMatrix(matrix));
        return "redirect:/customers/" + id + "/pricing?saved";
    }

    @PostMapping("/customers/{id}/pricing/contract")
    public String contract(@PathVariable long id, @RequestParam String partNumber,
                           @RequestParam(required=false) String unitPrice) {
        pricing().saveContract(id, partNumber, amount(unitPrice));
        return "redirect:/customers/" + id + "/pricing?saved";
    }
}

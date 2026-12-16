package net.errs.internal.system;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import net.errs.engine.ErrsException;
import net.errs.engine.pricing.PricingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** QA-8/F15: the pricing-page cost calculator must reject invalid cost
 *  input at the edge with 400 — the same bound every downstream consumer
 *  enforces — whether or not a matrix is configured (pre-fix: 200 with
 *  no preview when no matrix existed, 400 once one did). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PricingPageEdgeTest {

    @Autowired
    MockMvc mvc;

    @Test
    void calculatorCostIsValidatedAtTheEdge() throws Exception {
        mvc.perform(get("/system/pricing").param("cost", "-5"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing").param("cost", "abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing").param("cost", "0.123456"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/system/pricing"))
                .andExpect(status().isOk());
    }

    @Test
    void validateCostMirrorsEngineBounds() {
        PricingService.validateCost(null);
        PricingService.validateCost(BigDecimal.ZERO);
        PricingService.validateCost(new BigDecimal("12.3450"));
        assertThrows(ErrsException.Validation.class,
                () -> PricingService.validateCost(new BigDecimal("-0.01")));
        assertThrows(ErrsException.Validation.class,
                () -> PricingService.validateCost(new BigDecimal("0.123456")));
        assertThrows(ErrsException.Validation.class,
                () -> PricingService.validateCost(
                        new BigDecimal("12345678901234")));
    }
}

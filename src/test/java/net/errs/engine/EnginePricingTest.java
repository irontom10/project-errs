package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import net.errs.engine.pricing.PricingService;
import org.junit.jupiter.api.Test;

class EnginePricingTest {
    @Test void markupIsMonotoneAtTierBoundary() {
        var tiers = PricingService.parseMatrix("0,150\n5,100\n25,65\n100,45\n500,30");
        assertEquals(new BigDecimal("12.50"), PricingService.markup(new BigDecimal("5"), tiers));
        assertEquals(new BigDecimal("181.25"), PricingService.markup(new BigDecimal("125"), tiers));
        BigDecimal prev = BigDecimal.ZERO;
        for (int i=0; i<=60000; i++) {
            var price = PricingService.markup(BigDecimal.valueOf(i,2), tiers);
            assertTrue(price.compareTo(prev)>=0);
            prev=price;
        }
    }
    @Test void invalidMatricesRejected() {
        assertThrows(ErrsException.Validation.class, () -> PricingService.parseMatrix("5,10"));
        assertThrows(ErrsException.Validation.class, () -> PricingService.parseMatrix("0,10\n0,15"));
        assertThrows(ErrsException.Validation.class, () -> PricingService.parseMatrix("0,-5"));
    }
}

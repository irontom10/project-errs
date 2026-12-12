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
    @Test void percentagesAddOnOriginalCostWithoutCompounding() {
        var vendor = PricingService.parseMatrix("0,40");
        var category = PricingService.parseMatrix("0,30");
        assertEquals(new BigDecimal("170.00"), PricingService.stackedMarkup(
                new BigDecimal("100"), java.util.List.of(vendor, category)));
        assertEquals(new BigDecimal("190.00"), PricingService.stackedMarkup(
                new BigDecimal("100"), java.util.List.of(vendor, category,
                        PricingService.parseMatrix("0,20"))));
    }

    @Test void combinedFloorUsesMergedThresholdsNotIndividualFloors() {
        var a = PricingService.parseMatrix("0,100\n100,0");
        var b = PricingService.parseMatrix("0,0\n100,50\n150,0");
        var matrices = java.util.List.of(a, b);
        // At 100 the combined floor is 200, not the sum of independent floors.
        assertEquals(new BigDecimal("200.00"), PricingService.stackedMarkup(
                new BigDecimal("100"), matrices));
        assertEquals(new BigDecimal("225.00"), PricingService.stackedMarkup(
                new BigDecimal("150"), matrices));
        BigDecimal previous = BigDecimal.ZERO;
        for (int i=0; i<=30000; i++) {
            var price = PricingService.stackedMarkup(BigDecimal.valueOf(i, 2), matrices);
            assertTrue(price.compareTo(previous) >= 0, "cost cents " + i);
            previous = price;
        }
        // Half-cent contributions combine before final HALF_UP rounding.
        var small = PricingService.parseMatrix("0,0.5");
        assertEquals(new BigDecimal("1.01"), PricingService.stackedMarkup(
                BigDecimal.ONE, java.util.List.of(small, small)));
    }

    @Test void invalidMatricesRejected() {
        assertThrows(ErrsException.Validation.class, () -> PricingService.parseMatrix("5,10"));
        assertThrows(ErrsException.Validation.class, () -> PricingService.parseMatrix("0,10\n0,15"));
        assertThrows(ErrsException.Validation.class, () -> PricingService.parseMatrix("0,-5"));
    }
}

package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import net.errs.internal.reports.ReportCriteria;
import org.junit.jupiter.api.Test;

class EngineReportCriteriaTest {
    @Test
    void unknownReportDoesNotInventCriteria() {
        assertTrue(ReportCriteria.forReport("unknown").isEmpty());
    }
    @Test
    void selectorDefaultsAreRealOptions() {
        for (String id : java.util.List.of("inventory-complete-list", "parts-list",
                "inventory-selector", "ar-aging-detail", "gl-trial-balance",
                "ro-totals", "profit-detail", "profit-cust-list")) {
            var fields = ReportCriteria.forReport(id);
            assertEquals(fields.size(), fields.stream()
                    .map(ReportCriteria.Field::key).distinct().count());
            for (var field : fields) {
                if (!field.options().isEmpty()) {
                    assertTrue(field.options().stream()
                            .anyMatch(c -> c.value().equals(field.defaultValue())));
                }
            }
        }
    }
    @Test
    void inventoryHistoryUsesExistingPartAndReferenceKeys() {
        assertEquals(java.util.List.of("part", "q"),
                ReportCriteria.forReport("inventory-part-history").stream()
                        .map(ReportCriteria.Field::key).toList());
    }
    @Test
    void selectorPathsExposeRealFamilyFilters() {
        // Customer Source Of / Customer Type Of criteria (kb/16):
        // both families group by source/type and search q (id or name).
        assertEquals(java.util.List.of("q"), keys("cust-source"));
        assertEquals(java.util.List.of("q"), keys("cust-type"));
        // Repair Order selector paths (kb/16 rep_ro1 criteria):
        // every field must be a filter the family actually consumes.
        assertEquals(java.util.List.of("customerId", "writerId", "status"),
                keys("ro-totals"));
        assertEquals(java.util.List.of("writerId", "customerId"),
                keys("service-writer"));
        assertEquals(java.util.List.of("customerId"), keys("qe-labor-sub"));
        assertEquals(java.util.List.of("customerId"), keys("warranty"));
        assertEquals(java.util.List.of("customerId"), keys("wo-deleted"));
        assertEquals(java.util.List.of("customerId", "vendorId"),
                keys("sublet-detail"));
        // Profit Producer selector paths.
        assertEquals(java.util.List.of("scope", "customer"),
                keys("profit-detail"));
        assertEquals(java.util.List.of("segment"), keys("profit-cust-list"));
        // Vehicle selector paths.
        assertEquals(java.util.List.of("q", "make", "model", "trans",
                "axle", "air", "manFrom", "manTo", "zipFrom", "zipTo"),
                keys("vehicle-targeting"));
        assertEquals(java.util.List.of("q", "mileageFrom", "mileageTo"),
                keys("vehicle-service-due"));
        assertEquals(java.util.List.of("asset", "customer", "wo", "q"),
                keys("vehicle-custom-sub"));
    }
    private static java.util.List<String> keys(String id) {
        return ReportCriteria.forReport(id).stream()
                .map(ReportCriteria.Field::key).toList();
    }
}

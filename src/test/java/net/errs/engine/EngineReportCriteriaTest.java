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
                "inventory-selector", "ar-aging-detail", "gl-trial-balance")) {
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
}

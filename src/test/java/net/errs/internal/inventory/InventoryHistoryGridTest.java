package net.errs.internal.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Inventory History runs on the shared list grid: 200 + grid model
 *  shape + filter and sort assertions over the movement ledger
 *  (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class InventoryHistoryGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    InventoryService inventory;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/inventory/history"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        var model = res.getModelAndView().getModel();
        assertEquals(10, ((java.util.List<?>) model.get("columns")).size(),
                "ten grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
        assertEquals("occurredAt:desc",
                ((net.errs.common.web.ListGrid.Sort) model.get("sort")).value(),
                "the ledger must open newest-first");
    }

    @Test
    void ledgerFiltersAndSortsApply() {
        var all = inventory.historyPage(1, 500, Map.of());
        assertTrue(all.total() > 0, "the dev ledger carries movements");
        assertTrue(all.items().stream().allMatch(r ->
                r.occurredAt() != null && !r.occurredAt().isBlank()),
                "every movement carries a date");

        String number = all.items().get(0).partNumber();
        var filtered = inventory.historyPage(1, 500,
                Map.of("f_partNumber", number));
        assertTrue(filtered.total() >= 1);
        assertTrue(filtered.items().stream().allMatch(r ->
                r.partNumber().contains(number)),
                "the part filter must match literally");

        var asc = inventory.historyPage(1, 500,
                Map.of("order", "occurredAt:asc"));
        var dates = asc.items().stream()
                .map(InventoryService.MovementRow::occurredAt).toList();
        for (int i = 1; i < dates.size(); i++) {
            assertTrue(dates.get(i - 1).compareTo(dates.get(i)) <= 0,
                    "occurredAt:asc must sort ascending at index " + i);
        }
        var desc = inventory.historyPage(1, 500,
                Map.of("order", "occurredAt:desc"));
        var descDates = desc.items().stream()
                .map(InventoryService.MovementRow::occurredAt).toList();
        for (int i = 1; i < descDates.size(); i++) {
            assertTrue(descDates.get(i - 1).compareTo(
                    descDates.get(i)) >= 0,
                    "occurredAt:desc must sort descending at index " + i);
        }
    }
}

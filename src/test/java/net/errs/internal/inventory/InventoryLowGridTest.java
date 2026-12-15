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

/** Low Inventory runs on the shared list grid: 200 + grid model shape +
 *  filter and sort assertions against the standing low-stock predicate
 *  (campaign: unified list grid). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class InventoryLowGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    InventoryService inventory;

    @Test
    void pageRendersTheSharedGrid() throws Exception {
        MvcResult res = mvc.perform(get("/inventory/low"))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"),
                "the filter form must opt into live filtering");
        assertTrue(html.contains("errs-list-body"),
                "the result tbody must carry the live-list swap target");
        var model = res.getModelAndView().getModel();
        assertEquals(6, ((java.util.List<?>) model.get("columns")).size(),
                "six grid columns are defined");
        assertTrue(model.containsKey("sort"));
        assertTrue(model.containsKey("pagination"));
        assertTrue(model.containsKey("form"));
    }

    @Test
    void standingPredicateFiltersAndSortsApply() {
        var all = inventory.lowPage(1, 500, Map.of());
        assertTrue(all.total() > 0, "the dev ledger carries low stock");
        assertTrue(all.items().stream().allMatch(r ->
                r.minimumQuantity() != null
                        && r.onHand().compareTo(r.minimumQuantity()) < 0),
                "every row must sit below its minimum");

        String number = all.items().get(0).partNumber();
        var filtered = inventory.lowPage(1, 500,
                Map.of("f_partNumber", number));
        assertTrue(filtered.total() >= 1);
        assertTrue(filtered.items().stream().allMatch(r ->
                r.partNumber().contains(number)),
                "the part-number filter must match literally");

        var asc = inventory.lowPage(1, 500,
                Map.of("order", "partNumber:asc"));
        var numbers = asc.items().stream()
                .map(InventoryService.OnHandRow::partNumber).toList();
        // The dev collation is case/accent-insensitive; compare the same
        // way so SQL tie order never fakes a failure.
        for (int i = 1; i < numbers.size(); i++) {
            assertTrue(numbers.get(i - 1).compareToIgnoreCase(
                    numbers.get(i)) <= 0,
                    "partNumber:asc must sort ascending at index " + i);
        }
    }
}

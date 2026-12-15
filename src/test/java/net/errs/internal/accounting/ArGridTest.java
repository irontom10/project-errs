package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** AR list ported to the shared ListGrid: live-filter form, shared
 *  head/controls/pager fragments, legacy customer search fed into the
 *  shared count/row predicate. The engine-owned balance is not a grid
 *  column (no trusted SQL expression; see LISTS-OFFICE.md BLOCKED) —
 *  it stays on the per-customer AR detail page. The customer primary
 *  key is no longer a column or a search field; it stays in the row
 *  link and the sort tie breaker. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ArGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;

    @Test
    void arListRendersTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/accounting/ar"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Customer"), "column filter renders");
        assertTrue(html.contains("/accounting/ar/"),
                "the customer id stays in the row link");
        assertFalse(html.contains("id or name fragment"),
                "the legacy primary-key search hint is gone");
    }

    @Test
    void taxExemptFilterPartitionsTheSharedPredicate() {
        var all = accounting.customerGridPage(null, 1, 500, Map.of());
        assertTrue(all.total() > 0, "dev data has customers");
        var yes = accounting.customerGridPage(null, 1, 500,
                Map.of("f_taxExempt", "Y"));
        var no = accounting.customerGridPage(null, 1, 500,
                Map.of("f_taxExempt", "N"));
        assertEquals(all.total(), yes.total() + no.total(),
                "tax exempt filter partitions the list");
    }

    @Test
    void qSearchFeedsTheSharedPredicate() {
        var any = accounting.customerGridPage(null, 1, 25, Map.of());
        assertFalse(any.items().isEmpty());
        String name = (String) any.items().get(0).get("name");
        String fragment = name.length() > 3
                ? name.substring(0, 3) : name;
        var hit = accounting.customerGridPage(fragment, 1, 500, Map.of());
        assertTrue(hit.total() > 0, "q finds a name fragment");
        var miss = accounting.customerGridPage("zzz-no-such-customer",
                1, 500, Map.of());
        assertEquals(0, miss.total(), "q search shares the predicate");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/accounting/ar").param("order", "name:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"name:asc\""),
                "the sort button toggles to the opposite direction");
    }
}

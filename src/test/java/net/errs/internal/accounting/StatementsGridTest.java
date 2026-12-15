package net.errs.internal.accounting;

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

/** Customer statements ported to the shared ListGrid: the same
 *  customer predicate as the AR list (one shared count/row query),
 *  the legacy customer primary-key column replaced by the name
 *  column filter, and the Balance column from the engine's trusted
 *  SQL expression (ArService.customerBalanceSql — lists-r3
 *  integrator pass closing LISTS-OFFICE.md BLOCKED #1); the statement
 *  itself keeps the same engine-computed balance. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class StatementsGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;

    @Test
    void statementsRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/accounting/statements"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Customer"),
                "text column filter renders");
        assertTrue(html.contains("Minimum Credit Limit"),
                "number column range filter renders");
        assertTrue(html.contains("/accounting/statement/"),
                "the statement link stays in the row action");
    }

    @Test
    void nameFilterRestrictsTheSharedPredicate() {
        var all = accounting.customerGridPage(null, 1, 500, Map.of());
        assertTrue(all.total() > 0, "dev data has customers");
        String name = (String) all.items().get(0).get("name");
        String fragment = name.length() > 3
                ? name.substring(0, 3) : name;
        var filtered = accounting.customerGridPage(null, 1, 500,
                Map.of("f_name", fragment));
        assertTrue(filtered.total() >= 1,
                "a fragment of a listed name matches itself");
        assertTrue(filtered.total() <= all.total(),
                "the filter restricts the shared predicate");
        // The grid's LIKE runs on a case-insensitive collation, so the
        // row check must match case-insensitively too (a case variant
        // like "b8acc760" legitimately matches the "ACC" fragment).
        assertTrue(filtered.items().stream()
                .allMatch(r -> ((String) r.get("name")).toLowerCase()
                        .contains(fragment.toLowerCase())),
                "every returned row carries the fragment");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(get("/accounting/statements")
                        .param("order", "name:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"name:asc\""),
                "the sort button toggles to the opposite direction");
    }
}

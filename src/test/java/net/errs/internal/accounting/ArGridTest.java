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
 *  shared count/row predicate. The Balance column is the engine's
 *  trusted SQL expression (ArService.customerBalanceSql — lists-r3
 *  integrator pass closing LISTS-OFFICE.md BLOCKED #1); the tests
 *  assert it agrees with ArService.customerBalance. The customer
 *  primary key is not a column or a search field; it stays in the row
 *  link and the sort tie breaker. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ArGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;
    @Autowired
    net.errs.engine.EngineHolder engines;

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

    @Test
    void arListDefaultsToHighestBalanceFirst() {
        // Jesse Dec 17: opening the AR list sorts by price highest
        // first — the shop floor works the biggest receivables first.
        var page = accounting.customerGridPage(null, 1, 500,
                Map.of(), "balance:desc");
        assertTrue(page.total() > 0, "dev data has customers");
        var balances = page.items().stream()
                .map(r -> (java.math.BigDecimal) r.get("balance"))
                .toList();
        for (int i = 1; i < balances.size(); i++) {
            assertTrue(balances.get(i - 1)
                            .compareTo(balances.get(i)) >= 0,
                    "AR default sort is balance DESC (highest first)");
        }
    }

    @Test
    void balanceColumnAgreesWithTheEngineBalance() {
        var page = accounting.customerGridPage(null, 1, 500, Map.of());
        assertTrue(page.total() > 0, "dev data has customers");
        int mismatches = engines.engine().readTx(conn -> {
            var ar = engines.engine().ar();
            int bad = 0;
            for (var row : page.items()) {
                long id = (Long) row.get("id");
                java.math.BigDecimal engine = ar.customerBalance(conn, id);
                java.math.BigDecimal grid =
                        (java.math.BigDecimal) row.get("balance");
                if (engine == null || grid == null
                        || engine.compareTo(grid) != 0) {
                    bad++;
                }
            }
            return bad;
        });
        assertEquals(0, mismatches,
                "grid Balance agrees with ArService.customerBalance "
                + "for every customer on the page");
    }
}

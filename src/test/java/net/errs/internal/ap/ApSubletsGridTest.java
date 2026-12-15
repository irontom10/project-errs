package net.errs.internal.ap;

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

/** AP sublets ported to the shared ListGrid: live-filter form, shared
 *  head/controls/pager fragments, shop scope through the parent work
 *  order and no primary key column (the WO id stays in the row
 *  link). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ApSubletsGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ApModuleService ap;
    @Autowired
    net.errs.internal.customer.CustomerService customers;
    @Autowired
    net.errs.engine.EngineHolder engines;

    @Test
    void apSubletsRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/ap/sublets"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search WO #"), "column filter renders");
        assertFalse(html.contains("<th>Sublet ID</th>"),
                "the primary key column must not render");
        assertTrue(html.contains("/workorders/"),
                "the WO id stays in the row link");
    }

    @Test
    void columnFiltersAndQFeedTheSharedPredicate() {
        // A wiped dev database may hold no sublet lines; the fixture
        // guarantees the partition assertions have rows to work with
        // instead of depending on an imported history population.
        String run = String.valueOf(System.nanoTime());
        long customerId = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "Sublet Grid Test " + run));
        long woId = engines.engine().workOrders().createWo(
                "SUB-GRID-" + run, customerId, null, null, null,
                false, null, java.time.LocalDateTime.now());
        engines.engine().workOrders().addSublet(woId, null,
                "Grid sublet " + run, new java.math.BigDecimal("100.00"),
                new java.math.BigDecimal("60.00"), true);

        var any = ap.subletsGridPage(null, 1, 500, Map.of());
        assertTrue(any.total() > 0, "the sublet fixture is listed");
        var taxable = ap.subletsGridPage(null, 1, 500,
                Map.of("f_taxable", "Y"));
        var notTaxable = ap.subletsGridPage(null, 1, 500,
                Map.of("f_taxable", "N"));
        assertEquals(any.total(), taxable.total() + notTaxable.total(),
                "taxable filter partitions the list");
        var none = ap.subletsGridPage("zzz-no-such-text", 1, 500,
                Map.of());
        assertEquals(0, none.total(), "q search shares the predicate");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/ap/sublets").param("order", "cost:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"cost:asc\""),
                "the sort button toggles to the opposite direction");
    }
}
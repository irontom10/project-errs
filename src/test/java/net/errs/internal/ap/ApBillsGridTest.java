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

/** AP detail ported to the shared ListGrid: live-filter form, shared
 *  head/controls/pager fragments, the legacy status dropdown as an
 *  extra filter over the shared count/row predicate and no primary
 *  key column (the bill id stays in the row link). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ApBillsGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ApModuleService ap;

    @Test
    void apDetailRendersTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/ap"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Vendor"), "column filter renders");
        assertTrue(html.contains("Additional filters"),
                "status dropdown lives in the details block");
        assertFalse(html.contains("<th>Bill ID</th>"),
                "the primary key column must not render");
        assertTrue(html.contains("/ap/bills/"),
                "the bill id stays in the row link");
    }

    @Test
    void statusFilterPartitionsTheSharedPredicate() {
        var open = ap.billsGridPage("", "open", 1, 500, Map.of());
        var paid = ap.billsGridPage("", "paid", 1, 500, Map.of());
        var voided = ap.billsGridPage("", "void", 1, 500, Map.of());
        var all = ap.billsGridPage("", "all", 1, 500, Map.of());
        assertEquals(all.total(), open.total() + paid.total() + voided.total(),
                "status dropdown partitions the whole list");
        assertTrue(open.items().stream()
                .allMatch(b -> "posted".equals(b.status())));
    }

    @Test
    void qAndColumnFiltersFeedTheSamePredicate() {
        var any = ap.billsGridPage("", "all", 1, 500, Map.of());
        String vendor = any.items().get(0).vendor();
        var hit = ap.billsGridPage(vendor, "all", 1, 500, Map.of());
        assertTrue(hit.total() > 0, "q search finds the vendor's bills");
        assertTrue(hit.items().stream()
                .allMatch(b -> vendor.equals(b.vendor())));
        var balanced = ap.billsGridPage("", "all", 1, 500,
                Map.of("f_balanceMin", "0"));
        assertTrue(balanced.total() <= any.total(),
                "column filters restrict the shared predicate");
        assertTrue(balanced.items().stream()
                .allMatch(b -> b.balance().compareTo(
                        java.math.BigDecimal.ZERO) >= 0),
                "every returned row satisfies the column filter");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/ap").param("order", "balance:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"balance:asc\""),
                "the sort button toggles to the opposite direction");
    }
}
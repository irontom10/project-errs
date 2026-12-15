package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** AR aging ported to the shared ListGrid: shop-scoped shared
 *  count/row predicate, SQL due/bucket expressions so sorting and
 *  filtering cover the whole list, and the shared pager replacing the
 *  legacy 500-row truncation hint. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class AgingGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;

    @Test
    void agingRendersTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/accounting/aging"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Invoice #"), "column filter renders");
        assertTrue(html.contains("/reports/view/ar-aging-detail"),
                "the full-detail report link stays");
    }

    @Test
    void dueAndBucketAreConsistentAcrossTheWholeList() {
        var page = accounting.agingGridPage(1, 500, Map.of());
        assertTrue(page.total() > 0, "dev data has open charges");
        Set<String> buckets = Set.of("0-30", "31-60", "61-90", "90+");
        for (var row : page.items()) {
            assertEquals(0,
                    ((java.math.BigDecimal) row.get("total"))
                            .subtract((java.math.BigDecimal) row.get("paid"))
                            .compareTo((java.math.BigDecimal) row.get("due")),
                    "due is total minus allocated paid");
            assertTrue(buckets.contains((String) row.get("bucket")),
                    "bucket matches the aging() boundaries");
        }
        var old = accounting.agingGridPage(1, 500,
                Map.of("f_bucket", "90+"));
        assertTrue(old.items().stream()
                .allMatch(r -> "90+".equals(r.get("bucket"))),
                "the bucket filter restricts the shared predicate");
    }

    @Test
    void pagerReplacesTheTruncationHint() throws Exception {
        String html = mvc.perform(get("/accounting/aging"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("aria-label=\"Result pages\""),
                "the shared pager replaces the 500-row truncation");
        assertTrue(!html.contains("Showing first 500 of"),
                "the legacy truncation hint is gone");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/accounting/aging").param("order", "due:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"due:asc\""),
                "the sort button toggles to the opposite direction");
    }
}

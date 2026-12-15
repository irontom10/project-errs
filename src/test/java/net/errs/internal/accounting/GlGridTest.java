package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** GL transactions ported to the shared ListGrid: the inclusive
 *  [from, to] range and the column filters feed ONE shop-scoped
 *  predicate shared by the count and the row query. The legacy
 *  Report/Print buttons stay (named submitters so the live-list
 *  driver lets their native formaction submissions through) and
 *  malformed dates are rejected at the edge, not silently dropped. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class GlGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;

    @Test
    void glRendersTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/accounting/gl"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Entry #"), "column filter renders");
        assertTrue(html.contains("/reports/view/gl-general-journal"),
                "the legacy Report button keeps its report target");
        assertTrue(html.contains("/reports/print/gl-general-journal"),
                "the legacy Print button keeps its report target");
    }

    @Test
    void inclusiveDateRangeFeedsTheSharedPredicate() {
        var all = accounting.glGridPage(null, null, 1, 500, Map.of());
        assertTrue(all.total() > 0, "dev data has journal entries");
        var wide = accounting.glGridPage(
                LocalDate.of(2000, 1, 1), LocalDate.of(2100, 1, 1),
                1, 500, Map.of());
        assertEquals(all.total(), wide.total(),
                "a range covering every entry counts the whole list");
        String first = (String) all.items().get(0).get("date");
        LocalDate day = LocalDate.parse(first);
        var one = accounting.glGridPage(day, day, 1, 500, Map.of());
        assertTrue(one.total() >= 1 && one.total() <= all.total(),
                "a single-day range is a subset (ending day inclusive)");
        assertTrue(one.items().stream().allMatch(
                r -> first.equals(r.get("date"))),
                "the range restricts the shared predicate");
    }

    @Test
    void invalidRangeInputIsRejectedAtTheEdge() throws Exception {
        mvc.perform(get("/accounting/gl").param("from", "not-a-date"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void invertedDateRangeIsRejectedAtTheEdge() throws Exception {
        // QA-OFFICE F1: from > to is a validation error (matrix P9),
        // not a silently empty page — the grid's own column date
        // filters already reject the inverted case.
        mvc.perform(get("/accounting/gl")
                .param("from", "2026-12-15")
                .param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/accounting/gl").param("order", "date:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"date:asc\""),
                "the sort button toggles to the opposite direction");
    }
}

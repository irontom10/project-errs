package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Chart of accounts ported to the shared ListGrid: the shop-scoped
 *  predicate is shared by the count and the row query, the balance is
 *  the account's posted line sum as a trusted SQL expression (so it
 *  sorts and filters over the whole list), and the grid rows must
 *  match the legacy chart() read exactly. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ChartGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    AccountingService accounting;

    @Test
    void chartRendersTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/accounting/chart"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Code"), "column filter renders");
    }

    @Test
    void gridRowsMatchTheLegacyChartRead() {
        var legacy = accounting.chart();
        var grid = accounting.chartGridPage(1, 500, Map.of());
        assertEquals(legacy.size(), grid.total(),
                "the grid counts the whole chart");
        assertEquals(legacy.size(), grid.items().size(),
                "one page holds the whole dev chart");
        List<String> expected = new ArrayList<>();
        for (var row : legacy) {
            expected.add(row.get("code") + "|" + row.get("balance"));
        }
        List<String> actual = new ArrayList<>();
        for (var row : grid.items()) {
            actual.add(row.get("code") + "|" + row.get("balance"));
        }
        expected.sort(null);
        actual.sort(null);
        assertEquals(expected, actual,
                "codes and posted balances match the legacy read");
    }

    @Test
    void activeFilterPartitionsTheSharedPredicate() {
        var all = accounting.chartGridPage(1, 500, Map.of());
        assertTrue(all.total() > 0, "dev data has accounts");
        var yes = accounting.chartGridPage(1, 500,
                Map.of("f_active", "Y"));
        var no = accounting.chartGridPage(1, 500,
                Map.of("f_active", "N"));
        assertEquals(all.total(), yes.total() + no.total(),
                "the active filter partitions the chart");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/accounting/chart")
                                .param("order", "balance:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"balance:asc\""),
                "the sort button toggles to the opposite direction");
    }
}

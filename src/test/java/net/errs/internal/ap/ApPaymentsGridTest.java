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

/** AP payment history ported to the shared ListGrid: live-filter
 *  form, shared head/controls/pager fragments, legacy newest-first
 *  default order and no primary key column. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ApPaymentsGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ApModuleService ap;

    @Test
    void apPaymentsRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/ap/payments"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Vendor"), "column filter renders");
        assertFalse(html.contains("<th>Payment ID</th>"),
                "the primary key column must not render");
        assertTrue(html.contains("value=\"paidAt:asc\""),
                "newest-first default keeps the paidAt toggle");
    }

    @Test
    void columnFiltersFeedTheSharedPredicate() {
        var any = ap.paymentsGridPage(null, 1, 500, Map.of());
        assertTrue(any.total() > 0, "dev data has AP payments");
        String method = (String) any.items().get(0).get("method");
        var filtered = ap.paymentsGridPage(null, 1, 500,
                Map.of("f_method", method));
        assertTrue(filtered.total() > 0);
        assertTrue(filtered.items().stream()
                .allMatch(p -> method.equals(p.get("method"))),
                "every returned row satisfies the column filter");
        var none = ap.paymentsGridPage("zzz-no-such-text", 1, 500,
                Map.of());
        assertEquals(0, none.total(), "q search shares the predicate");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/ap/payments").param("order", "amount:asc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"amount:desc\""),
                "the sort button toggles to the opposite direction");
    }
}
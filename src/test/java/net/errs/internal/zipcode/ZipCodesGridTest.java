package net.errs.internal.zipcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** Zip codes ported to the shared ListGrid: live-filter form, shared
 *  head/controls/pager fragments, shop-scoped shared count/row
 *  predicate, legacy q search fed into it, inline row edit/delete
 *  forms outside the grid form. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ZipCodesGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ZipCodeService zips;

    @Test
    void zipCodesRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/system/zip-codes"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Zip"), "column filter renders");
        assertTrue(html.contains(">Save</button>"),
                "inline row edit form renders");
        assertTrue(html.contains(">Delete</button>"),
                "row delete form renders");
        assertTrue(html.contains("Add Zip Code"),
                "the add form still renders");
    }

    @Test
    void gridPredicateIsShopScopedAndShared() {
        var all = zips.gridPage(null, 1, 500, Map.of());
        assertEquals(zips.list(null).size(), all.total(),
                "grid total matches the unpaginated shop zip list");
        assertTrue(all.total() > 0, "dev data has zip codes");
        String city = (String) all.items().get(0).get("city");
        String fragment = city != null && city.length() > 3
                ? city.substring(0, 3) : city;
        var hit = zips.gridPage(fragment, 1, 500, Map.of());
        assertTrue(hit.total() > 0, "q finds a city fragment");
        var miss = zips.gridPage("zzz-no-such-zip", 1, 500, Map.of());
        assertEquals(0, miss.total(), "q search shares the predicate");
        var one = zips.gridPage(null, 1, 1, Map.of());
        assertEquals(1, one.items().size());
        assertEquals(all.total(), one.pages(),
                "1-row pages report one page per record");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/system/zip-codes").param("order", "zip:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"zip:asc\""),
                "the sort button toggles to the opposite direction");
    }
}
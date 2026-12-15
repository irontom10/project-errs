package net.errs.internal.system;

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

/** User management ported to the shared ListGrid: live-filter form,
 *  shared head/controls/pager fragments, shop-scoped shared
 *  count/row predicate, row mutation forms outside the grid form. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class UsersGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    SystemService system;

    @Test
    void usersRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/system/users"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Username"), "column filter renders");
        assertTrue(html.contains(">Update</button>"),
                "row mutation form renders outside the grid form");
        assertTrue(html.contains("Save permissions"),
                "permissions section still renders");
    }

    @Test
    void gridPredicateIsShopScopedAndShared() {
        var page = system.usersGridPage(1, 500, Map.of());
        assertEquals(system.users().size(), page.total(),
                "grid total matches the unpaginated shop user list");
        var yes = system.usersGridPage(1, 500, Map.of("f_active", "Y"));
        var no = system.usersGridPage(1, 500, Map.of("f_active", "N"));
        assertEquals(page.total(), yes.total() + no.total(),
                "active filter partitions the list");
        var one = system.usersGridPage(1, 1, Map.of());
        assertEquals(1, one.items().size());
        assertEquals(page.total(), one.pages(),
                "1-row pages report one page per record");
    }

    @Test
    void sortTogglesOverTheSharedPredicate() throws Exception {
        String sorted = mvc.perform(
                        get("/system/users").param("order", "created:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"created:asc\""),
                "the sort button toggles to the opposite direction");
        String filtered = mvc.perform(get("/system/users")
                        .param("f_username", "zzz-no-such-user"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(filtered.contains("No users."),
                "no-match page renders the empty state");
        assertEquals(0, system.usersGridPage(1, 50,
                Map.of("f_username", "zzz-no-such-user")).total());
    }
}
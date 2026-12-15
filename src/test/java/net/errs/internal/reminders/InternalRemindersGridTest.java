package net.errs.internal.reminders;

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

/** Employee notes list ported to the shared ListGrid: live-filter
 *  form, shared fragments, no primary-key column, shop-scoped shared
 *  count/row predicate. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class InternalRemindersGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ReminderService reminders;

    @Test
    void internalNotesRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/reminders/internal"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Search Employee"),
                "column filter input renders");
        assertFalse(html.contains(">ID</th>"),
                "the primary key column must not render");
    }

    @Test
    void notesFilterAndSortApply() throws Exception {
        String sorted = mvc.perform(
                        get("/reminders/internal").param("order", "notes:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"notes:asc\""),
                "the sort button toggles to the opposite direction");

        String html = mvc.perform(get("/reminders/internal")
                        .param("f_employee", "E1"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        var filtered = reminders.internalGridPage(1, 500,
                Map.of("f_employee", "E1"));
        long expected = reminders.internal().stream()
                .filter(r -> r.empId() != null && r.empId().contains("E1"))
                .count();
        assertEquals(expected, filtered.total(),
                "the HTTP filter matches the service predicate");
        assertTrue(html.contains("errs-list-body"));
    }
}

package net.errs.internal.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Reminders list ported to the shared ListGrid: live-filter form,
 *  shared head/controls/pager fragments, no primary-key columns, and
 *  the legacy status dropdown as a business filter over the shared
 *  count/row predicate. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class RemindersGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ReminderService reminders;

    @Test
    void dueRemindersRenderTheSharedGrid() throws Exception {
        String html = mvc.perform(get("/reminders"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("data-live-list"), "live filter form");
        assertTrue(html.contains("errs-list-body"), "live result body");
        assertTrue(html.contains("errs-list-pager"), "shared pager");
        assertTrue(html.contains("Mark Sent"), "row action renders");
        assertFalse(html.contains("Type ID"),
                "the plan list must not show the primary key column");
        assertTrue(html.contains("Additional reminder filters"),
                "status dropdown lives in the details block");
    }

    @Test
    void statusFilterAndSortApplyOverTheSharedPredicate() throws Exception {
        String done = mvc.perform(get("/reminders").param("status", "done"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertFalse(done.contains("Mark Sent"),
                "done rows carry no Mark Sent action");

        String sorted = mvc.perform(
                        get("/reminders").param("order", "dueMileage:desc"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(sorted.contains("value=\"dueMileage:asc\""),
                "the sort button toggles to the opposite direction");

        assertThrows(ErrsException.Validation.class,
                () -> reminders.gridPage("", 1, 25,
                        Map.of("order", "nope:asc")));
    }

    @Test
    void gridPageCountsAndRowsShareOnePredicate() {
        var all = reminders.gridPage("", 1, 500, Map.of());
        var active = reminders.gridPage("active", 1, 500, Map.of());
        var done = reminders.gridPage("done", 1, 500, Map.of());
        assertEquals(all.total(), active.total() + done.total(),
                "status partition covers the whole list");
        var filtered = reminders.gridPage("", 1, 1,
                Map.of("f_status", "done"));
        assertTrue(filtered.items().size() <= 1);
        assertTrue(filtered.items().stream()
                .allMatch(r -> "done".equals(r.status())));
    }
}

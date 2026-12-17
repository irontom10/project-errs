package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Legacy two-window routing (QA fix-wo item 3): /workorders is the
 * "Open Workorders" window (open WOs only, no tabs — owo*.png), the
 * tabbed "All Open Tickets" window (opentickets.png) lives at
 * /workorders/tickets, and old ?tab= links redirect there. The
 * estimates controller keeps rendering the shared template WITH tabs.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderRoutingTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;
    @Autowired
    WorkOrderViewService view;

    @Test
    void workOrdersRouteIsTheOpenWoWindowWithoutTabs() throws Exception {
        MvcResult res = mvc.perform(get("/workorders"))
                .andExpect(status().isOk()).andReturn();
        var model = res.getModelAndView().getModel();
        assertEquals(false, model.get("showTabs"),
                "the open-WO window must not carry the ticket tabs");
        assertEquals("Open Work Orders", model.get("title"));
        String html = res.getResponse().getContentAsString();
        assertFalse(html.contains("Open Estimates"),
                "the tab nav must be absent from the open-WO window");
        // The open-WO scope holds: every listed row is an editable
        // status (the same filter the legacy owo window used).
        @SuppressWarnings("unchecked")
        List<OpenTickets.Row> rows =
                (List<OpenTickets.Row>) model.get("rows");
        for (OpenTickets.Row r : rows) {
            assertTrue(List.of("open", "in_progress", "waiting")
                            .contains(r.status()),
                    "row " + r.number() + " must be an open status, got "
                            + r.status());
        }
    }

    @Test
    void ticketsRouteKeepsTheTabbedWindow() throws Exception {
        MvcResult res = mvc.perform(get("/workorders/tickets"))
                .andExpect(status().isOk()).andReturn();
        var model = res.getModelAndView().getModel();
        assertEquals("workorders", model.get("tab"));
        assertEquals("All Open Tickets", model.get("title"));
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("Open Estimates"),
                "the tab nav must render in the All Open Tickets window");
        assertTrue(html.contains("Unpaid Counter Sales"));
    }

    @Test
    void counterTabOfTheTicketsWindow() throws Exception {
        MvcResult res = mvc.perform(
                        get("/workorders/tickets").param("tab", "counter"))
                .andExpect(status().isOk()).andReturn();
        assertEquals("counter",
                res.getModelAndView().getModel().get("tab"));
        assertTrue(res.getResponse().getContentAsString()
                .contains("Unpaid Counter Sales"));
    }

    @Test
    void legacyTabLinksRedirectToTheTicketsWindow() throws Exception {
        mvc.perform(get("/workorders").param("tab", "counter"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=counter"));
        mvc.perform(get("/workorders").param("tab", "estimates"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=estimates"));
        // The estimates tab still lands on its own controller.
        mvc.perform(get("/workorders/tickets").param("tab", "estimates"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/estimates"));
    }

    @Test
    void unknownTabsAreValidationNotCrashes() throws Exception {
        mvc.perform(get("/workorders").param("tab", "bogus"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/workorders/tickets").param("tab", "bogus"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void estimatesWindowKeepsItsTabs() throws Exception {
        MvcResult res = mvc.perform(get("/estimates"))
                .andExpect(status().isOk()).andReturn();
        assertTrue(res.getResponse().getContentAsString()
                        .contains("Open Estimates"),
                "the shared template must keep the tabs for /estimates");
    }

    /** kb/07 WO delete: the open-WO window must carry the delete
     *  row affordance + toolbar button (was estimates-only, leaving
     *  the "Delete Open Work Orders" menu item a dead link). The
     *  counter tab lists completed sales and offers no delete. */
    @Test
    void openWoWindowCarriesTheLegacyDeleteAffordance() throws Exception {
        String number = "WO-DEL-" + System.nanoTime();
        long customerId = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "DEL TEST " + System.nanoTime()));
        long id = engines.engine().workOrders().createWo(
                number, customerId, null, null, null, false,
                "delete affordance", null);
        try {
            String html = mvc.perform(get("/workorders").param("q", number))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("Delete Work Order"),
                    "the open-WO window must carry the delete toolbar button");
            assertTrue(html.contains(
                            "data-delete=\"/workorders/" + id + "/delete\""),
                    "WO rows must carry the delete affordance");
            assertTrue(html.contains(
                            "Are you sure you want to delete this Work Order?"),
                    "the legacy confirm caption must be wired");
            String counterHtml = mvc.perform(
                            get("/workorders/tickets").param("tab", "counter"))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertFalse(counterHtml.contains("ticket-delete-form"),
                    "the counter tab must not offer delete");
        } finally {
            engines.engine().workOrders().deleteOpen(id, "test cleanup");
        }
        String after = mvc.perform(get("/workorders").param("q", number))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertFalse(after.contains("data-delete=\"/workorders/" + id
                        + "/delete\""),
                "a deleted WO must leave the open list");
    }

    /** WO detail status card (legacy frmWorkOrderSub Status combo):
     *  a dropdown of the available statuses replaces the read-only
     *  label, the Work placeholder row is gone, and the POST sets
     *  the status directly (garbage is a 400, no write). */
    @Test
    void detailStatusComboSetsTheStatus() throws Exception {
        long customerId = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "COMBO TEST " + System.nanoTime()));
        long id = engines.engine().workOrders().createWo(
                "WO-COMBO-" + System.nanoTime(), customerId, null, null,
                null, false, "status combo", null);
        try {
            String html = mvc.perform(get("/workorders/" + id))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("a2k-statuscombo"),
                    "the status card must render the combo");
            assertTrue(html.contains("In Work"),
                    "the combo lists the legacy status labels");
            assertTrue(html.contains("action=\"/workorders/" + id
                            + "/status\""),
                    "the combo posts to the status endpoint");
            assertFalse(html.contains("class=\"k\">Work</span>"),
                    "the Work placeholder row is gone");
            mvc.perform(post("/workorders/" + id + "/status")
                            .param("status", "waiting"))
                    .andExpect(redirectedUrl("/workorders/" + id));
            assertEquals("waiting", view.lineWindowStatus(id),
                    "the combo POST sets the status");
            mvc.perform(post("/workorders/" + id + "/status")
                            .param("status", "bogus"))
                    .andExpect(status().isBadRequest());
            assertEquals("waiting", view.lineWindowStatus(id),
                    "a garbage status is a 400 with no write");
        } finally {
            engines.engine().workOrders().deleteOpen(id, "test cleanup");
        }
    }
}

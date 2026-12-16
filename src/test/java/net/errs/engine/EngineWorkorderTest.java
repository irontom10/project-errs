package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.Map;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.workorder.WorkOrderViewService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** Work order lifecycle through the web API: create, lines, complete
 *  with AR posting, reopen/reclose, validation and duplicate guards,
 *  plus read-only access to imported historical work orders. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineWorkorderTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CustomerService customers;
    @Autowired
    WorkOrderViewService view;
    @Autowired
    net.errs.engine.EngineHolder engines;

    private long newCustomer() {
        return customers.create(Map.of(
                "customerKind", "business",
                "companyName", "WO TEST " + System.nanoTime()));
    }

    private MvcResult call(String url, Object body, int expected)
            throws Exception {
        return mvc.perform(post(url)
                .contentType("application/json")
                .content(mapper.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn();
    }

    private long createWo(long customerId, Map<String, String> extra)
            throws Exception {
        Map<String, Object> body = new java.util.HashMap<>(
                Map.of("customerId", String.valueOf(customerId)));
        body.putAll(extra);
        MvcResult res = call("/api/v1/workorders", body, 200);
        String text = res.getResponse().getContentAsString();
        return Long.parseLong(text.replaceAll("\\D+", ""));
    }

    @Test
    void fullLifecycleWithArPosting() throws Exception {
        long cust = newCustomer();
        long woId = createWo(cust, Map.of("taxRate", "0.07",
                "complaint", "test complaint"));

        call("/api/v1/workorders/" + woId + "/labor",
                Map.of("description", "diag time", "hours", "1",
                        "rate", "100", "taxable", "true",
                        "warranty", "false"), 200);
        call("/api/v1/workorders/" + woId + "/parts",
                Map.of("description", "test part", "quantity", "2",
                        "unitPrice", "10.50", "taxable", "true",
                        "warranty", "false"), 200);

        var totals = engines.engine().readTx(
                c -> engines.engine().workOrders().computeTotals(c, woId));
        // labor 100.00 + parts 21.00 = 121.00 gross; tax 7% = 8.47
        assertEquals(0, totals.grandTotal()
                .compareTo(new java.math.BigDecimal("129.47")));

        MvcResult done = call("/api/v1/workorders/" + woId + "/complete",
                Map.of("method", "CREDIT", "terms", "13"), 200);
        assertTrue(done.getResponse().getContentAsString()
                .contains("invoiceId"));

        // invoice posted with the engine total
        var inv = view.invoice(woId);
        assertEquals("129.47", String.valueOf(inv.get("total")));

        // reopen then reclose posts a second, linked invoice
        call("/api/v1/workorders/" + woId + "/reopen",
                Map.of("reason", "test reopen"), 200);
        call("/api/v1/workorders/" + woId + "/reclose",
                Map.of("method", "CREDIT", "terms", "13"), 200);
        assertEquals(2, view.invoiceCount(woId));
    }

    @Test
    void negativeHoursRejected() throws Exception {
        long woId = createWo(newCustomer(), Map.of());
        call("/api/v1/workorders/" + woId + "/labor",
                Map.of("description", "bad", "hours", "-1",
                        "rate", "50", "taxable", "false",
                        "warranty", "false"), 400);
    }

    @Test
    void duplicateWoNumberRejected() throws Exception {
        Map<String, Object> body = Map.of(
                "customerId", String.valueOf(newCustomer()),
                "woNumber", "DUP-WO-" + System.nanoTime());
        call("/api/v1/workorders", body, 200);
        call("/api/v1/workorders", body, 409);
    }

    @Test
    void deleteOpenWorkOrder() throws Exception {
        long woId = createWo(newCustomer(), Map.of());
        call("/api/v1/workorders/" + woId + "/delete",
                Map.of("reason", "test delete"), 200);
        assertTrue(view.openList("", 500).stream()
                .noneMatch(r -> r.id() == woId));
    }

    @Test
    void missingReferencesOnCreateRejectedAtTheEdge() throws Exception {
        // QA-5/F7: a well-formed but nonexistent customerId (or
        // assetId) used to fall through to the FK violation and
        // surface as Invariant 500 ("work order insert failed").
        // The r2 sweep covered parse-level bad input; missing
        // references are validated at the service edge now.
        call("/api/v1/workorders", Map.of(
                "customerId", "999999999",
                "woNumber", "F7A-" + System.nanoTime()), 400);
        call("/api/v1/workorders", Map.of(
                "customerId", String.valueOf(newCustomer()),
                "assetId", "999999999",
                "woNumber", "F7B-" + System.nanoTime()), 400);
    }

    @Test
    void importedHistoricalWorkOrdersReadable() {
        assertTrue(view.openList("", 5).size() <= 5);
        assertTrue(view.closedList("", null, null, null, 5).size() <= 5);
    }
}
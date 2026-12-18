package net.errs.internal.accounting;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import net.errs.internal.customer.CustomerService;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

/** Identifier rule (docs/shared-list-grid.md): database primary keys
 *  are routing values only. Regression coverage for the AR surfaces
 *  that used to leak them: the payment-history grid on the AR detail
 *  page showed the customer_payment primary key as its first column,
 *  the printed statement heading showed the customer primary key and
 *  the AR list API still searched on CAST(customer_id AS CHAR). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class AccountingIdentifierLeakTest {

    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> planted = new ArrayList<>();

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CustomerService customers;

    /** Customer with one open AR invoice and one allocated payment;
     *  returns [customerId, invoiceId, paymentReference]. The company
     *  name carries no digits so a numeric q can only ever be a
     *  primary-key search. */
    private Object[] openArWithPayment() throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "LEAKCUST"));
        planted.add(cust);
        MvcResult wo = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("customerId", String.valueOf(cust)))))
                .andExpect(status().isOk()).andReturn();
        long woId = Long.parseLong(wo.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        mvc.perform(post("/api/v1/workorders/" + woId + "/labor")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "leak labor", "hours", "2",
                        "rate", "50", "taxable", "false",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        MvcResult done = mvc.perform(post("/api/v1/workorders/" + woId
                + "/complete")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("method", "CREDIT", "terms", "13"))))
                .andExpect(status().isOk()).andReturn();
        long invId = Long.parseLong(done.getResponse().getContentAsString()
                .replaceAll("^.*invoiceId\"?\\s*:\\s*\"?(\\d+).*$", "$1"));
        String ref = "LEAKAR-" + System.nanoTime();
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", ref)
                .param("invoiceId", String.valueOf(invId))
                .param("allocAmount", "100.00"))
                .andExpect(status().is3xxRedirection());
        return new Object[] { cust, invId, ref };
    }

    /** Customer with an open AR invoice and no payments. */
    private long openArWithoutPayment() throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "LEAKCUSTNOPAY"));
        planted.add(cust);
        MvcResult wo = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("customerId", String.valueOf(cust)))))
                .andExpect(status().isOk()).andReturn();
        long woId = Long.parseLong(wo.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        mvc.perform(post("/api/v1/workorders/" + woId + "/labor")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "leak labor", "hours", "1",
                        "rate", "50", "taxable", "false",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/workorders/" + woId + "/complete")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("method", "CREDIT", "terms", "13"))))
                .andExpect(status().isOk());
        return cust;
    }

    @Test
    void arDetailPaymentHistoryUsesBusinessColumns() throws Exception {
        Object[] t = openArWithPayment();
        String html = mvc.perform(get("/accounting/ar/" + t[0]))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        // legacy frmARCustomerPayments columns (vm/shots/apg10.png),
        // rendered through the shared ListGrid head fragment
        assertTrue(html.contains(">Method</span>"), "method column");
        assertTrue(html.contains(">Reference</span>"),
                "check-number column");
        assertTrue(html.contains((String) t[2]),
                "the payment reference renders");
        assertFalse(html.contains(">Payment</span>"),
                "the primary key column must not render");
        // pagination chrome: pager + rows-per-page control
        assertTrue(html.contains("aria-label=\"Result pages\""),
                "the payment history has a pager");
        assertTrue(html.contains("Rows per page"),
                "the payment history has a page-size control");
    }

    @Test
    void arPaymentHistoryPaginates() throws Exception {
        Object[] t = openArWithPayment();
        long cust = (Long) t[0];
        String refA = (String) t[2];
        // references must not be substrings of each other so the
        // page-split assertions below are unambiguous; the engine
        // requires allocations summing to the payment, so the second
        // payment gets its own (fully allocated) invoice
        String refB = "LEAKB-" + System.nanoTime();
        MvcResult wo2 = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("customerId", String.valueOf(cust)))))
                .andExpect(status().isOk()).andReturn();
        long wo2Id = Long.parseLong(wo2.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        mvc.perform(post("/api/v1/workorders/" + wo2Id + "/labor")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "leak labor 2", "hours", "1",
                        "rate", "50", "taxable", "false",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        MvcResult done2 = mvc.perform(post("/api/v1/workorders/" + wo2Id
                + "/complete")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("method", "CREDIT", "terms", "13"))))
                .andExpect(status().isOk()).andReturn();
        long inv2 = Long.parseLong(done2.getResponse().getContentAsString()
                .replaceAll("^.*invoiceId\"?\\s*:\\s*\"?(\\d+).*$", "$1"));
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "50.00")
                .param("reference", refB)
                .param("method", "CASH")
                .param("invoiceId", String.valueOf(inv2))
                .param("allocAmount", "50.00"))
                .andExpect(status().is3xxRedirection());
        // newest first (received DESC, id tie break): page 1 holds
        // the newer CASH payment (refB), page 2 the CREDIT one (refA)
        String p1 = mvc.perform(get("/accounting/ar/" + cust)
                .param("size", "1"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(p1.contains(refB), "page 1 shows the newest payment");
        assertFalse(p1.contains(refA), "page 1 hides older payments");
        String p2 = mvc.perform(get("/accounting/ar/" + cust)
                .param("size", "1").param("page", "2"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(p2.contains(refA), "page 2 shows the older payment");
        assertFalse(p2.contains(refB), "page 2 hides the newer one");
    }

    @Test
    void arDetailPaymentHistoryEmptyState() throws Exception {
        long cust = openArWithoutPayment();
        String html = mvc.perform(get("/accounting/ar/" + cust))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("No payments recorded."),
                "empty payment history renders an empty state");
        long bare = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "LEAKCUSTBARE"));
        planted.add(bare);
        html = mvc.perform(get("/accounting/ar/" + bare))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("No open AR."),
                "AR grids render an empty state for a customer "
                        + "without invoices");
    }

    @Test
    void statementHeadingShowsNameNotPrimaryKey() throws Exception {
        Object[] t = openArWithPayment();
        String html = mvc.perform(get("/accounting/statement/" + t[0]))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("STATEMENT —"),
                "the heading renders");
        assertTrue(html.contains(">LEAKCUST</span>"),
                "the heading names the customer");
        assertFalse(html.contains("customer " + t[0]),
                "the primary key must not be a heading identifier");
    }

    @Test
    void arListApiSearchDoesNotTakeThePrimaryKey() throws Exception {
        Object[] t = openArWithPayment();
        long cust = (Long) t[0];
        JsonNode byId = mapper.readTree(mvc.perform(
                        get("/api/v1/accounting/ar")
                        .param("q", String.valueOf(cust)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString()).get("rows");
        for (JsonNode row : byId) {
            assertFalse(row.get("id").asLong() == cust,
                    "q must not find a customer by primary key");
        }
        JsonNode byName = mapper.readTree(mvc.perform(
                        get("/api/v1/accounting/ar")
                        .param("q", "LEAKCUST"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString()).get("rows");
        boolean found = false;
        for (JsonNode row : byName) {
            if (row.get("id").asLong() == cust) {
                found = true;
            }
        }
        assertTrue(found, "q still finds the customer by name");
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}
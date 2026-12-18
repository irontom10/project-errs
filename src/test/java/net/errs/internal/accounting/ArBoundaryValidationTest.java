package net.errs.internal.accounting;

import java.util.ArrayList;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** AR payment boundary validation (bug-hunt-r2, round-1 handoff):
 *  the API and the payment form must reject malformed/missing payment
 *  payloads as 400 Validation at the edge — never raw parse
 *  exceptions (500) — and the reference (idempotency key) is required
 *  on both surfaces. Mirrors ApApiController/ApModuleService guards. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ArBoundaryValidationTest {

    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> planted = new ArrayList<>();

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CustomerService customers;

    /** Customer with one completed-to-AR WO; returns [customerId,
     *  woId, invoiceId] with a 100.00 invoice (ArPaymentFormTest
     *  fixture pattern). */
    private Object[] openArInvoice() throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "ARBOUND " + System.nanoTime()));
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
                        "description", "ar boundary labor", "hours", "2",
                        "rate", "50", "taxable", "false",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        MvcResult done = mvc.perform(post("/api/v1/workorders/" + woId
                + "/complete")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "method", "CREDIT", "terms", "13"))))
                .andExpect(status().isOk()).andReturn();
        long invId = Long.parseLong(done.getResponse().getContentAsString()
                .replaceAll("^.*invoiceId\"?\\s*:\\s*\"?(\\d+).*$", "$1"));
        return new Object[] { cust, woId, invId };
    }

    private String body(Object... kv) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return mapper.writeValueAsString(m);
    }

    // ---------- API surface ----------

    @Test
    void apiPaymentRequiresReference() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        String allocations = "[{\"invoiceId\":\"" + t[2]
                + "\",\"amount\":\"100.00\"}]";
        // missing reference
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00",
                        "allocations", mapper.readValue(
                                allocations, List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("reference")));
        // blank reference
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", "  ",
                        "allocations", mapper.readValue(
                                allocations, List.class))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void apiPaymentRejectsMalformedFieldsWith400() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        // malformed amount
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "abc", "reference", "R1")))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("amount")));
        // malformed receivedAt
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", "R2",
                        "receivedAt", "not-a-date")))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("receivedAt")));
        // malformed allocation invoiceId
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", "R3",
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"abc\","
                                + "\"amount\":\"100.00\"}]", List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("invoiceId")));
        // allocations not an array
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", "R4",
                        "allocations", "nope")))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("array")));
    }

    @Test
    void apiOverWidthReferenceIs400Not500() throws Exception {
        // Effective width is the derived journal key "PAYMENT-" + ref
        // (8 chars) into VARCHAR(120): 112 chars fits exactly, 113 is
        // a Validation 400 at the edge — never a DB Invariant 500.
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json")
                .content(body("amount", "100.00", "reference", "R".repeat(113),
                        "allocations", mapper.readValue(
                                "[{\"invoiceId\":\"" + t[2]
                                + "\",\"amount\":\"100.00\"}]", List.class))))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("reference")));
    }

    @Test
    void pageOverWidthReferenceIs400Not500() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", "R".repeat(113))
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void apiRefundWithoutAmountIs400NotNpe500() throws Exception {
        Object[] t = openArInvoice();
        mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/refund")
                .contentType("application/json")
                .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void apiPaymentPostsAndReplayIsDuplicate() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        String ref = "ARBOUND-" + System.nanoTime();
        String payload = body("amount", "100.00", "reference", ref,
                "allocations", mapper.readValue(
                        "[{\"invoiceId\":\"" + t[2]
                        + "\",\"amount\":\"100.00\"}]", List.class));
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json").content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.posted").isNumber());
        mvc.perform(post("/api/v1/accounting/ar/" + cust + "/payments")
                .contentType("application/json").content(payload))
                .andExpect(status().isConflict());
    }

    // ---------- Page form surface ----------

    @Test
    void pagePaymentRequiresNonBlankReference() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                "check number")));
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", "   ")
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pagePaymentRejectsMalformedFieldsWith400() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        String ref = "ARBOUND2-" + System.nanoTime();
        // malformed datePaid
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", ref)
                .param("datePaid", "garbage")
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("datePaid")));
        // malformed amount
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "abc")
                .param("reference", ref)
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("amount")));
        // malformed invoiceId
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", ref)
                .param("invoiceId", "abc")
                .param("allocAmount", "100.00"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("invoiceId")));
    }

    @Test
    void pagePaymentHappyPathStillRedirects() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", "ARBOUND3-" + System.nanoTime())
                .param("datePaid", "2026-12-01")
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().is3xxRedirection());
    }

    // ---------- Date parameters ----------

    @Test
    void badDateParametersAre400Not500() throws Exception {
        mvc.perform(get("/accounting/closing").param("date", "abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/accounting/closing")
                .param("date", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
        mvc.perform(get("/api/v1/accounting/trial")
                .param("from", "abc"))
                .andExpect(status().isBadRequest());
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}

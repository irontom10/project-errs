package net.errs.internal.accounting;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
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

/** The AR payment page form (legacy frmARPayMult shape): a post with
 *  invoice ids but no paired allocAmount fields must reach the engine
 *  validation, not die on the null list (regression: NPE -> 500). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ArPaymentFormTest {

    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> planted = new ArrayList<>();

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CustomerService customers;
    @Autowired
    net.errs.engine.EngineHolder engines;

    /** Customer with one completed-to-AR WO; returns [customerId,
     *  woId, invoiceId] with a 100.00 invoice. */
    private Object[] openArInvoice() throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "ARFORM " + System.nanoTime()));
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
                        "description", "ar form labor", "hours", "2",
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

    @Test
    void invoiceIdsWithoutAllocAmountsAreValidationNot500()
            throws Exception {
        Object[] t = openArInvoice();
        mvc.perform(post("/accounting/ar/" + t[0] + "/payment")
                .param("amount", "100.00")
                .param("invoiceId", String.valueOf(t[2])))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pairedAllocationPostsAndClearsBalance() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        // Unique receipt reference: journal_entries.uq_journal_source
        // (shop_id, source_kind, source_reference) persists across runs
        // on the shared dev DB — a fixed/NULL reference collides on the
        // second run (409 Duplicate instead of the redirect).
        mvc.perform(post("/accounting/ar/" + cust + "/payment")
                .param("amount", "100.00")
                .param("reference", "ARFORM-" + System.nanoTime())
                .param("invoiceId", String.valueOf(t[2]))
                .param("allocAmount", "100.00"))
                .andExpect(status().is3xxRedirection());
        BigDecimal balance = engines.engine().readTx(
                c -> engines.engine().ar().customerBalance(c, cust));
        assertEquals(0, balance.compareTo(BigDecimal.ZERO));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}

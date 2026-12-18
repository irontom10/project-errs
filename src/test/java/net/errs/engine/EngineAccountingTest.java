package net.errs.engine;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.math.BigDecimal;
import java.util.Map;
import net.errs.internal.accounting.AccountingService;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** Accounting read views + AR payment posting through the engine:
 *  invoice -> payment allocation -> zero balance, ceilings, duplicate
 *  reference guard, trial-balance integrity, historical reads. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineAccountingTest {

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
    AccountingService accounting;
    @Autowired
    net.errs.engine.EngineHolder engines;

    private long newCustomer() {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "ACC TEST " + System.nanoTime()));
        planted.add(id);
        return id;
    }

    private MvcResult call(String url, Object body, int expected)
            throws Exception {
        return mvc.perform(post(url)
                .contentType("application/json")
                .content(mapper.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn();
    }

    /** Creates a WO, adds one labor line, completes with AR terms.
     *  Returns [customerId, woId, invoiceId]. */
    private Object[] openArInvoice() throws Exception {
        long cust = newCustomer();
        MvcResult wo = call("/api/v1/workorders",
                Map.of("customerId", String.valueOf(cust)), 200);
        long woId = Long.parseLong(wo.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        call("/api/v1/workorders/" + woId + "/labor",
                Map.of("description", "acct test labor", "hours", "2",
                        "rate", "50", "taxable", "false",
                        "warranty", "false"), 200);
        MvcResult done = call("/api/v1/workorders/" + woId + "/complete",
                Map.of("method", "CREDIT", "terms", "13"), 200);
        String body = done.getResponse().getContentAsString();
        long invId = Long.parseLong(body.replaceAll(
                "^.*invoiceId\"?\\s*:\\s*\"?(\\d+).*$", "$1"));
        return new Object[] {cust, woId, invId};
    }

    @Test
    void paymentAllocationClearsBalance() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        long invId = (Long) t[2];

        BigDecimal balanceBefore = engines.engine().readTx(
                c -> engines.engine().ar().customerBalance(c, cust));
        assertTrue(balanceBefore.signum() > 0);

        call("/api/v1/accounting/ar/" + cust + "/payments",
                Map.of("amount", "100.00", "method", "CHECK",
                        "reference", "ACCREF-" + System.nanoTime(),
                        "allocations", java.util.List.of(Map.of(
                                "invoiceId", String.valueOf(invId),
                                "amount", "100.00"))), 200);

        BigDecimal balanceAfter = engines.engine().readTx(
                c -> engines.engine().ar().customerBalance(c, cust));
        assertEquals(0, balanceAfter.compareTo(BigDecimal.ZERO));
    }

    @Test
    void overpaymentRejected() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        long invId = (Long) t[2];
        // invoice total is 100.00; allocate 500 exceeds the ceiling.
        // Caller error => Validation 400 (mirrors the AP ceiling
        // reclassification 9c91dcb and the AP over-payment test); the
        // old Invariant 500 was the FIXES-AP SUSPECTED defect.
        call("/api/v1/accounting/ar/" + cust + "/payments",
                Map.of("amount", "500.00", "method", "CHECK",
                        "reference", "ACCOVER-" + System.nanoTime(),
                        "allocations", java.util.List.of(Map.of(
                                "invoiceId", String.valueOf(invId),
                                "amount", "500.00"))), 400);
    }

    @Test
    void duplicateReferenceRejected() throws Exception {
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        long invId = (Long) t[2];
        String ref = "ACCDUP-" + System.nanoTime();
        call("/api/v1/accounting/ar/" + cust + "/payments",
                Map.of("amount", "100.00", "method", "CASH",
                        "reference", ref,
                        "allocations", java.util.List.of(Map.of(
                                "invoiceId", String.valueOf(invId),
                                "amount", "100.00"))), 200);
        call("/api/v1/accounting/ar/" + cust + "/payments",
                Map.of("amount", "100.00", "method", "CASH",
                        "reference", ref,
                        "allocations", java.util.List.of(Map.of(
                                "invoiceId", String.valueOf(invId),
                                "amount", "100.00"))), 409);
    }

    @Test
    void missingCustomerOnPaymentRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep: the customer ref carried straight
        // into the INSERT — a well-formed but nonexistent customerId
        // fell through to the FK violation (fk_customer_payment_
        // customer) and surfaced as Invariant 500 ("payment insert
        // failed"). The allocation invoice ref was already validated
        // at the edge ("unknown invoice") — confirmed alongside.
        Object[] t = openArInvoice();
        long cust = (Long) t[0];
        call("/api/v1/accounting/ar/999999999/payments",
                Map.of("amount", "10.00", "method", "CHECK",
                        "reference", "ACCFK-" + System.nanoTime(),
                        "allocations", java.util.List.of(Map.of(
                                "invoiceId", "999999999",
                                "amount", "10.00"))), 400);
        call("/api/v1/accounting/ar/" + cust + "/payments",
                Map.of("amount", "10.00", "method", "CHECK",
                        "reference", "ACCFK2-" + System.nanoTime(),
                        "allocations", java.util.List.of(Map.of(
                                "invoiceId", "999999999",
                                "amount", "10.00"))), 400);
    }

    @Test
    void refundExplicitlyUnsupported() throws Exception {
        Object[] t = openArInvoice();
        mvc.perform(post("/api/v1/accounting/ar/" + t[0] + "/refund")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "amount", "10.00", "reason", "x"))))
                .andExpect(status().isConflict());
    }

    @Test
    void trialBalanceBalances() {
        var rows = accounting.trialBalance(null, null);
        BigDecimal dr = BigDecimal.ZERO;
        BigDecimal cr = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            dr = dr.add((BigDecimal) r.get("debit"));
            cr = cr.add((BigDecimal) r.get("credit"));
        }
        assertEquals(0, dr.compareTo(cr),
                "trial balance debits must equal credits");
    }

    @Test
    void glEntryReadAndDetail() throws Exception {
        openArInvoice();
        var list = accounting.glEntries(null, null, null);
        assertTrue(list.size() > 0);
        long entryId = (Long) list.get(list.size() - 1).get("id");
        var detail = accounting.glEntry(entryId);
        assertTrue(!((java.util.List<?>) detail.get("lines")).isEmpty());
    }

    @Test
    void historicalAccountingReadable() throws Exception {
        mvc.perform(get("/api/v1/accounting/chart"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/accounting/aging"))
                .andExpect(status().isOk());
        assertTrue(accounting.arList().size() > 0);
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}
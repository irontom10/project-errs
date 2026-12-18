package net.errs.internal.workorder;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The closed work order API list: per-row totals must come from the
 *  engine (fee/discount/tax included) and agree with the invoice
 *  grand total. Regression: SQL SUM math dropped charges and tax. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ClosedWorkOrderApiTest {

    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> planted = new ArrayList<>();

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CustomerService customers;

    /** WO with 100.00 taxable labor + 21.00 taxable parts + a 5.00
     *  fee, 7% tax: invoice grand total 134.47. Returns [woId, total,
     *  woNumber]. */
    private Object[] completedWoWithFeeAndTax() throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "CLOSEDTOT " + System.nanoTime()));
        planted.add(cust);
        String number = "CLOSEDQ-" + System.nanoTime();
        MvcResult wo = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "customerId", String.valueOf(cust),
                        "taxRate", "0.07",
                        "woNumber", number))))
                .andExpect(status().isOk()).andReturn();
        long woId = Long.parseLong(wo.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        mvc.perform(post("/api/v1/workorders/" + woId + "/labor")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "closed total labor", "hours", "1",
                        "rate", "100", "taxable", "true",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/workorders/" + woId + "/parts")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "closed total part", "quantity", "2",
                        "unitPrice", "10.50", "taxable", "true",
                        "warranty", "false"))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/workorders/" + woId + "/charges")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "kind", "fee", "description", "shop supplies",
                        "amount", "5.00", "taxable", "false"))))
                .andExpect(status().isOk());
        MvcResult done = mvc.perform(post("/api/v1/workorders/" + woId
                + "/complete")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "method", "CREDIT", "terms", "13"))))
                .andExpect(status().isOk()).andReturn();
        JsonNode body = mapper.readTree(
                done.getResponse().getContentAsString());
        return new Object[] { woId,
                new BigDecimal(body.get("total").asText()), number };
    }

    private JsonNode findClosedRow(long woId) throws Exception {
        MvcResult res = mvc.perform(
                get("/api/v1/workorders/closed")
                        .param("page", "1").param("size", "500"))
                .andExpect(status().isOk()).andReturn();
        for (JsonNode row : mapper.readTree(
                res.getResponse().getContentAsString())) {
            if (row.get("workOrderId").asLong() == woId) {
                return row;
            }
        }
        return null;
    }

    @Test
    void closedListTotalMatchesInvoiceGrandTotal() throws Exception {
        Object[] t = completedWoWithFeeAndTax();
        long woId = (Long) t[0];
        BigDecimal invoiceTotal = (BigDecimal) t[1];
        // 121.00 lines + 5.00 fee + 8.47 tax = 134.47
        assertEquals(0, invoiceTotal.compareTo(new BigDecimal("134.47")));
        JsonNode row = findClosedRow(woId);
        assertTrue(row != null, "WO " + woId + " missing from closed list");
        assertEquals(0, new BigDecimal(row.get("workOrderTotal").asText())
                .compareTo(invoiceTotal));
    }

    @Test
    void openWorkOrdersAreAbsentFromTheClosedList() throws Exception {
        long cust = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "CLOSEDOPEN " + System.nanoTime()));
        planted.add(cust);
        MvcResult wo = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("customerId", String.valueOf(cust)))))
                .andExpect(status().isOk()).andReturn();
        long woId = Long.parseLong(wo.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        assertTrue(findClosedRow(woId) == null,
                "open WO " + woId + " must not appear in the closed list");
    }

    @Test
    void closedListAcceptsQAndClampsPageAndSize() throws Exception {
        Object[] t = completedWoWithFeeAndTax();
        String number = (String) t[2];
        MvcResult res = mvc.perform(get("/api/v1/workorders/closed")
                .param("q", number).param("page", "1").param("size", "500"))
                .andExpect(status().isOk()).andReturn();
        JsonNode rows = mapper.readTree(
                res.getResponse().getContentAsString());
        assertEquals(1, rows.size());
        assertEquals(number, rows.get(0).get("workOrderNumber").asText());
        // Out-of-contract values clamp instead of failing (cap 500).
        mvc.perform(get("/api/v1/workorders/closed")
                .param("q", number).param("page", "0").param("size", "1000"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/workorders/closed")
                .param("page", "-3").param("size", "0"))
                .andExpect(status().isOk());
    }

    @Test
    void htmxVariantRendersTheRowsFragment() throws Exception {
        Object[] t = completedWoWithFeeAndTax();
        mvc.perform(get("/api/v1/workorders/closed")
                .header("HX-Request", "true")
                .param("q", (String) t[2]))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString(
                                (String) t[2])));
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}

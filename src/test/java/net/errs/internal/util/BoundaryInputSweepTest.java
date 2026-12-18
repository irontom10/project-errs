package net.errs.internal.util;

import net.errs.engine.TestEnv;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** Boundary validation sweep across the internal domain
 *  (bug-hunt-r2): form/API inputs that reach raw parseLong/parseInt/
 *  BigDecimal/LocalDate parsing must come back as 400 Validation at
 *  the edge (net.errs.internal.util.Boundary), never as raw
 *  NumberFormatException/DateTimeParseException 500s. One
 *  representative endpoint per converted surface; every request below
 *  is malformed, so nothing is persisted except the shared customer
 *  and WO fixtures (same lifetime policy as ArBoundaryValidationTest). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class BoundaryInputSweepTest {

    private final List<Long> planted = new ArrayList<>();

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    CustomerService customers;
    @Autowired
    DataSource ds;

    private final List<Long> assetIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long a : assetIds) {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM assets WHERE asset_id = ?")) {
                ps.setLong(1, a);
                ps.executeUpdate();
            }
        }
    }

    private String body(Object... kv) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return mapper.writeValueAsString(m);
    }

    private long customer(String tag) {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "R2SWEEP-" + tag + "-" + System.nanoTime()));
        planted.add(id);
        return id;
    }

    private long wo() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(body("customerId",
                        String.valueOf(customer("WO")))))
                .andExpect(status().isOk()).andReturn();
        return mapper.readTree(r.getResponse().getContentAsString())
                .get("workOrderId").asLong();
    }

    private long asset() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO assets (asset_kind, unit_number)"
                     + " VALUES ('vehicle', ?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "R2S-" + System.nanoTime());
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                long id = rs.getLong(1);
                assetIds.add(id);
                return id;
            }
        }
    }

    // ---------- Work Order API ----------

    @Test
    void woApiRejectsMalformedInputWith400() throws Exception {
        long id = wo();
        // malformed customerId on create
        mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(body("customerId", "abc")))
                .andExpect(status().isBadRequest());
        // malformed hours on addLabor
        mvc.perform(post("/api/v1/workorders/" + id + "/labor")
                .contentType("application/json")
                .content(body("description", "sweep", "hours", "abc",
                        "rate", "10", "taxable", "false",
                        "warranty", "false")))
                .andExpect(status().isBadRequest());
        // malformed quantity on addPart
        mvc.perform(post("/api/v1/workorders/" + id + "/parts")
                .contentType("application/json")
                .content(body("description", "sweep",
                        "quantity", "abc", "unitPrice", "1",
                        "taxable", "false", "warranty", "false")))
                .andExpect(status().isBadRequest());
    }

    // ---------- Work Order page forms ----------

    @Test
    void woPageRejectsMalformedFormInputWith400() throws Exception {
        long id = wo();
        // malformed sublet money
        mvc.perform(post("/workorders/" + id + "/sublets")
                .param("description", "sweep")
                .param("salePrice", "abc")
                .param("cost", "1")
                .param("taxable", "false"))
                .andExpect(status().isBadRequest());
        // malformed charge amount
        mvc.perform(post("/workorders/" + id + "/charges")
                .param("kind", "misc")
                .param("description", "sweep")
                .param("amount", "abc")
                .param("taxable", "false"))
                .andExpect(status().isBadRequest());
        // malformed punch employeeId
        mvc.perform(post("/workorders/" + id + "/punch")
                .param("employeeId", "abc")
                .param("kind", "in"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void woPaymentDialogRejectsMalformedDateWith400() throws Exception {
        // completed-to-invoice WO so postPayment gets past the
        // invoice-summary guard to the paymentDate boundary
        long cust = customer("WOPAY");
        MvcResult wo = mvc.perform(post("/api/v1/workorders")
                .contentType("application/json")
                .content(body("customerId", String.valueOf(cust))))
                .andExpect(status().isOk()).andReturn();
        long woId = mapper.readTree(
                wo.getResponse().getContentAsString())
                .get("workOrderId").asLong();
        mvc.perform(post("/api/v1/workorders/" + woId + "/labor")
                .contentType("application/json")
                .content(body("description", "sweep labor",
                        "hours", "2", "rate", "50",
                        "taxable", "false", "warranty", "false")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/workorders/" + woId + "/complete")
                .contentType("application/json")
                .content(body("method", "CREDIT", "terms", "13")))
                .andExpect(status().isOk());
        mvc.perform(post("/workorders/" + woId + "/payment")
                .param("checkNumber", "SWEEP-" + System.nanoTime())
                .param("paymentDate", "garbage")
                .param("payment1", "100.00"))
                .andExpect(status().isBadRequest());
    }

    // ---------- Estimate surfaces ----------

    @Test
    void estimateSurfacesRejectMalformedInputWith400() throws Exception {
        long cust = customer("EST");
        // page create: malformed customerId
        mvc.perform(post("/estimates")
                .param("customerId", "abc")
                .param("problem", "sweep"))
                .andExpect(status().isBadRequest());
        // page create: malformed validUntil (parsed before any insert)
        mvc.perform(post("/estimates")
                .param("customerId", String.valueOf(cust))
                .param("problem", "sweep")
                .param("validUntil", "garbage"))
                .andExpect(status().isBadRequest());
        // api create: malformed customerId
        mvc.perform(post("/api/v1/estimates")
                .contentType("application/json")
                .content(body("customerId", "abc")))
                .andExpect(status().isBadRequest());
        // api create + malformed line quantity
        MvcResult r = mvc.perform(post("/api/v1/estimates")
                .contentType("application/json")
                .content(body("customerId", String.valueOf(cust),
                        "problem", "sweep")))
                .andExpect(status().isOk()).andReturn();
        long estId = mapper.readTree(
                r.getResponse().getContentAsString())
                .get("estimateId").asLong();
        mvc.perform(post("/api/v1/estimates/" + estId + "/lines")
                .contentType("application/json")
                .content(body("kind", "labor", "description", "sweep",
                        "quantity", "abc", "unitPrice", "1",
                        "taxable", "false")))
                .andExpect(status().isBadRequest());
    }

    // ---------- Vehicle page forms ----------

    @Test
    void vehicleLinkRejectsMalformedCustomerIdWith400() throws Exception {
        long asset = asset();
        mvc.perform(post("/vehicles/" + asset + "/links")
                .param("customerId", "abc")
                .param("kind", "owner"))
                .andExpect(status().isBadRequest());
    }

    // ---------- System user forms ----------

    @Test
    void systemUserFormsRejectMalformedEmployeeIdWith400()
            throws Exception {
        // malformed employeeId throws before any user is created
        mvc.perform(post("/system/users")
                .param("username", "r2sweep" + System.nanoTime())
                .param("password", "x12345678")
                .param("employeeId", "abc"))
                .andExpect(status().isBadRequest());
    }

    // ---------- Report date filters ----------

    @Test
    void reportDateFiltersRejectMalformedInputWith400() throws Exception {
        // page view + print
        mvc.perform(get("/reports/view/com-family").param("from", "abc"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/reports/print/com-family")
                .param("to", "not-a-date"))
                .andExpect(status().isBadRequest());
        // api json
        mvc.perform(get("/api/v1/reports/com-family")
                .param("from", "abc"))
                .andExpect(status().isBadRequest());
        // api csv
        mvc.perform(get("/api/v1/reports/com-family/csv")
                .param("from", "abc"))
                .andExpect(status().isBadRequest());
    }

    // ---------- Inverted page-level date ranges ----------

    @Test
    void invertedPageLevelDateRangesAreRejectedWith400() throws Exception {
        // QA-OFFICE F1 established the contract for the GL range
        // (matrix P9: reject min>max with 400, not a silent empty
        // page); the sweep extends it to every page-level from/to
        // surface. One-sided and equal ranges stay valid.
        mvc.perform(get("/accounting/gl")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/accounting/trial")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/accounting/trial")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/workorders/closed")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/accounting/trial")
                .param("from", "2026-12-15"))
                .andExpect(status().isOk());
        mvc.perform(get("/workorders/closed")
                .param("from", "2026-12-15").param("to", "2026-12-15"))
                .andExpect(status().isOk());
        // QA-4: reports share the contract — an inverted range used
        // to render a silently empty report on every family that
        // consumes from/to (page view, print, api json, api csv).
        mvc.perform(get("/reports/view/com-family")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/reports/print/com-family")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/reports/com-family")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/reports/com-family/csv")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/reports/gl-trial-balance")
                .param("from", "2026-12-15").param("to", "2026-12-01"))
                .andExpect(status().isBadRequest());
        // A valid range stays 200.
        mvc.perform(get("/reports/view/com-family")
                .param("from", "2026-12-01").param("to", "2026-12-15"))
                .andExpect(status().isOk());
    }

    @Test
    void invertedReportParamsAreRejectedAtConstruction() {
        // Defence in depth: the canonical constructor enforces the
        // contract for any caller, not just the HTTP edge.
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new net.errs.internal.reports.ReportService
                        .ReportParams(
                                java.time.LocalDate.of(2026, 12, 15),
                                java.time.LocalDate.of(2026, 12, 1),
                                Map.of(), 0, 100, "", "asc"));
        // One-sided and equal ranges stay constructible.
        new net.errs.internal.reports.ReportService.ReportParams(
                null, null, Map.of(), 0, 100, "", "asc");
        new net.errs.internal.reports.ReportService.ReportParams(
                java.time.LocalDate.of(2026, 12, 15),
                java.time.LocalDate.of(2026, 12, 15),
                Map.of(), 0, 100, "", "asc");
    }

    @AfterEach
    void closeCustomers() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}

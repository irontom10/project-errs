package net.errs.engine;

import java.util.ArrayList;
import java.util.List;
import net.errs.engine.TestEnv;
import org.junit.jupiter.api.AfterEach;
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

    private final List<Long> planted = new ArrayList<>();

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
    @Autowired
    javax.sql.DataSource dataSource;

    private long newCustomer() {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "WO TEST " + System.nanoTime()));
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
    void missingReferencesOnLinePathsRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep: the WO line paths carried reference
        // ids straight into INSERT — a well-formed but nonexistent
        // laborCodeId/employeeId (labor line) or vendorId (part/sublet
        // line) fell through to the FK violation and surfaced as
        // Invariant 500 ("database failure"). Same class as QA-5/F7
        // (create paths); the partId ref was already edge-validated.
        long woId = createWo(newCustomer(), Map.of());

        // labor line: labor_code / employee refs
        call("/api/v1/workorders/" + woId + "/labor",
                Map.of("description", "diag", "hours", "1", "rate", "50",
                        "taxable", "false", "warranty", "false",
                        "laborCodeId", "999999999"), 400);
        call("/api/v1/workorders/" + woId + "/labor",
                Map.of("description", "diag", "hours", "1", "rate", "50",
                        "taxable", "false", "warranty", "false",
                        "employeeId", "999999999"), 400);

        // part line: vendor ref (partId already validated by the
        // stock_item lookup — "unknown part_id")
        call("/api/v1/workorders/" + woId + "/parts",
                Map.of("description", "filter", "quantity", "1",
                        "unitPrice", "10", "taxable", "false",
                        "warranty", "false", "vendorId", "999999999"),
                400);
        call("/api/v1/workorders/" + woId + "/parts",
                Map.of("description", "filter", "quantity", "1",
                        "unitPrice", "10", "taxable", "false",
                        "warranty", "false", "partId", "999999999"),
                400);

        // sublet line: vendor ref
        call("/api/v1/workorders/" + woId + "/sublets",
                Map.of("description", "outside shop", "salePrice", "100",
                        "cost", "80", "taxable", "false",
                        "vendorId", "999999999"), 400);

        // charge line: the WO itself is the only reference (locked and
        // validated by requireEditable) — the seeded WO is the fixture;
        // the 200 proves the path binds and inserts (QA-6 F8 zero-row
        // lesson: never declare a path clean on zero rows).
        call("/api/v1/workorders/" + woId + "/charges",
                Map.of("kind", "fee", "description", "shop supplies",
                        "amount", "5", "taxable", "false"), 200);
    }

    @Test
    void existingLineReferencesStillInsert() throws Exception {
        // Fixture-backed happy paths for the same refs (QA-6 F8 lesson:
        // a validation that rejects everything would pass the red probe
        // above): real labor code + employee + vendor + part keep
        // inserting at 200.
        long woId = createWo(newCustomer(), Map.of());
        long codeId = Long.parseLong(call("/api/v1/labor/codes",
                Map.of("code", "FKC-" + System.nanoTime(),
                        "title", "fk sweep labor", "defaultHours", "1",
                        "taxable", "true", "active", "true"),
                200).getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        long empId = Long.parseLong(call("/api/v1/employees",
                Map.of("code", "FKE-" + System.nanoTime(),
                        "firstName", "Fk", "lastName", "Sweep"),
                200).getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        long vendorId = Long.parseLong(call("/api/v1/vendors",
                Map.of("vendorCode", "FKV-" + System.nanoTime(),
                        "name", "Fk Sweep Vendor", "active", "true"),
                201).getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        long partId = newPart();

        call("/api/v1/workorders/" + woId + "/labor",
                Map.of("description", "diag", "hours", "1", "rate", "50",
                        "taxable", "false", "warranty", "false",
                        "laborCodeId", String.valueOf(codeId),
                        "employeeId", String.valueOf(empId)), 200);
        call("/api/v1/workorders/" + woId + "/parts",
                Map.of("description", "filter", "quantity", "1",
                        "unitPrice", "10", "taxable", "false",
                        "warranty", "false",
                        "partId", String.valueOf(partId),
                        "vendorId", String.valueOf(vendorId)), 200);
        call("/api/v1/workorders/" + woId + "/sublets",
                Map.of("description", "outside shop", "salePrice", "100",
                        "cost", "80", "taxable", "false",
                        "vendorId", String.valueOf(vendorId)), 200);
    }

    @Test
    void technicianAndVehicleRefsRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep confirmations (already validated at
        // the service edge — assign/changeVehicle): a nonexistent
        // employee/asset on the WO form paths is 400, not a raw FK 500.
        long woId = createWo(newCustomer(), Map.of());
        mvc.perform(org.springframework.test.web.servlet.request
                .MockMvcRequestBuilders.post("/workorders/" + woId
                        + "/assign")
                .param("employeeId", "999999999"))
                .andExpect(status().isBadRequest());
        mvc.perform(org.springframework.test.web.servlet.request
                .MockMvcRequestBuilders.post("/workorders/" + woId
                        + "/vehicle")
                .param("assetId", "999999999"))
                .andExpect(status().isBadRequest());
    }

    /** Non-stock fixture part (stock_item FALSE): addPart only moves
     *  inventory for stock items, and the REJECT policy would otherwise
     *  400 a zero-on-hand consume. */
    private long newPart() throws Exception {
        try (var c = dataSource.getConnection()) {
            return TestEnv.insertReturnKey(c,
                    "INSERT INTO parts (part_number, description,"
                    + " stock_item, minimum_quantity, reorder_quantity)"
                    + " VALUES (?, 'FK sweep non-stock part', FALSE, 0, 0)",
                    "FKP-" + System.nanoTime());
        }
    }

    @Test
    void importedHistoricalWorkOrdersReadable() {
        assertTrue(view.openList("", 5).size() <= 5);
        assertTrue(view.closedList("", null, null, null, 5).size() <= 5);
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(dataSource, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}
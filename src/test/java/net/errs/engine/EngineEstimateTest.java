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
import net.errs.internal.estimate.EstimateViewService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** Quick Estimates lifecycle: create, lines, engine-computed totals,
 *  conversion to a work order (single, idempotent), validation. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineEstimateTest {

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
    EstimateViewService view;
    @Autowired
    net.errs.engine.EngineHolder engines;

    private long newCustomer() {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "EST TEST " + System.nanoTime()));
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

    @Test
    void createLinesAndConvert() throws Exception {
        long cust = newCustomer();
        MvcResult created = call("/api/v1/estimates",
                Map.of("customerId", String.valueOf(cust),
                        "problem", "test problem"), 200);
        long estId = Long.parseLong(created.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));

        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "labor", "description", "diag",
                        "quantity", "2", "unitPrice", "50",
                        "taxable", "true"), 200);
        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "part", "description", "filter",
                        "quantity", "1", "unitPrice", "19.99",
                        "taxable", "true"), 200);

        var detail = view.detail(estId);
        assertEquals(0, ((java.math.BigDecimal) detail.get("total"))
                .compareTo(new java.math.BigDecimal("119.99")));

        MvcResult conv = call("/api/v1/estimates/" + estId + "/convert",
                Map.of("woNumber", "ESTWO-" + System.nanoTime()), 200);
        long woId = Long.parseLong(conv.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        assertTrue(woId > 0);
        // converting twice is rejected (estimate no longer draft/sent)
        call("/api/v1/estimates/" + estId + "/convert",
                Map.of("woNumber", "ESTWO2-" + System.nanoTime()), 409);
    }

    @Test
    void invalidLineRejected() throws Exception {
        long estId = Long.parseLong(call("/api/v1/estimates",
                Map.of("customerId", String.valueOf(newCustomer())),
                200).getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "labor", "description", "bad",
                        "quantity", "-1", "unitPrice", "50",
                        "taxable", "false"), 400);
    }

    @Test
    void missingCustomerOnCreateRejectedAtTheEdge() throws Exception {
        // QA-5/F7: same class as the work-order create gap — a
        // nonexistent customerId fell through to the FK violation
        // and surfaced as Invariant 500 ("estimate insert failed").
        call("/api/v1/estimates", Map.of(
                "customerId", "999999999",
                "estimateNumber", "F7E-" + System.nanoTime()), 400);
    }

    @Test
    void missingLineReferencesRejectedAtTheEdge() throws Exception {
        // QA-8 FK-existence sweep: estimate line refs carried straight
        // into the INSERT — a well-formed but nonexistent partId
        // (fk_est_line_part) or laborCodeId (fk_est_line_labor) fell
        // through to the FK violation and surfaced as Invariant 500
        // ("database failure"). Same class as QA-5/F7 (create).
        long estId = Long.parseLong(call("/api/v1/estimates",
                Map.of("customerId", String.valueOf(newCustomer())),
                200).getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "part", "description", "filter",
                        "quantity", "1", "unitPrice", "19.99",
                        "taxable", "false", "partId", "999999999"),
                400);
        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "labor", "description", "diag",
                        "quantity", "1", "unitPrice", "50",
                        "taxable", "false", "laborCodeId", "999999999"),
                400);
        // Baseline: an existing labor code still inserts (fixture-backed
        // happy path — a validation that rejected everything would pass
        // the probes above).
        long codeId = Long.parseLong(call("/api/v1/labor/codes",
                Map.of("code", "FKCE-" + System.nanoTime(),
                        "title", "fk sweep labor", "defaultHours", "1",
                        "taxable", "true", "active", "true"),
                200).getResponse().getContentAsString()
                .replaceAll("\\D+", ""));
        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "labor", "description", "diag",
                        "quantity", "1", "unitPrice", "50",
                        "taxable", "false",
                        "laborCodeId", String.valueOf(codeId)), 200);
        // Baseline: the ref-less kinds (sublet/fee/discount) still
        // insert — the seeded estimate is the fixture; the 200 proves
        // the path binds (QA-6 F8 zero-row lesson). Ref-ful happy
        // paths are covered by createLinesAndConvert (labor/part kinds
        // without refs) and the conversion battery.
        call("/api/v1/estimates/" + estId + "/lines",
                Map.of("kind", "fee", "description", "shop supplies",
                        "quantity", "1", "unitPrice", "5",
                        "taxable", "false"), 200);
    }

    @Test
    void importedHistoricalEstimatesReadable() {
        assertTrue(view.list("", 5).size() <= 5);
    }
    @Test
    void openTicketEstimateListAndDelete() throws Exception {
        long cust=newCustomer();
        String number="E-TICKET-"+System.nanoTime();
        long id=engines.engine().estimates().createEstimate(number,cust,null,"ticket test",null);
        var page=view.tickets(number,1,25,Map.of());
        assertEquals(1,page.total());
        assertEquals(number,page.items().get(0).number());
        assertEquals(id,page.items().get(0).id());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/estimates")
                .param("q",number)).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.view()
                        .name("internal/pages/workorder/open-tickets"));
        engines.engine().estimates().deleteOpen(id);
        assertEquals(0,view.tickets(number,1,25,Map.of()).total());
    }

    @AfterEach
    void closeFixtures() {
        TestEnv.deleteCustomerFixtures(ds, planted.stream()
                .mapToLong(Long::longValue).toArray());
        planted.clear();

    }
}
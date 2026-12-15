package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Raw customer-id leak fix (QA item 1) regressions.
 *  No report family may expose the internal customer id as a column —
 *  customer-family reports identify rows by business name instead —
 *  and the Customer History customerId filter accepts a numeric id or
 *  a name search, because the id is no longer visible on the report
 *  for the user to copy. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ReportCustomerIdentityTest {

    @Autowired MockMvc mvc;
    @Autowired DataSource ds;
    @Autowired CustomerService customers;
    @Autowired ObjectMapper mapper;
    @Autowired EngineHolder engines;
    @Autowired List<ReportFamily> families;

    private final List<Long> custIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long c : custIds) {
            exec("DELETE FROM work_orders WHERE customer_id = ?", c);
            exec("DELETE FROM customers WHERE customer_id = ?", c);
        }
        custIds.clear();
    }

    private long insert(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private JsonNode api(String url, String key, String value)
            throws Exception {
        String json = mvc.perform(get(url).param(key, value))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        return mapper.readTree(json);
    }

    @Test
    void noFamilyExposesRawCustomerId() {
        assertTrue(families.size() > 0, "report families registered");
        for (ReportFamily f : families) {
            for (ReportService.Column col : f.columns()) {
                assertFalse("customerId".equals(col.key()),
                        f.reportId() + " exposes the raw customerId column");
                assertFalse("ID".equals(col.label())
                                || "Customer ID".equals(col.label()),
                        f.reportId() + " exposes a raw-id column label ("
                        + col.label() + ")");
            }
        }
    }

    @Test
    void custHistoryShowsNamesAndFiltersByIdOrName() throws Exception {
        long shopId = engines.engine().config().shopId();
        String name = "RPTID-" + System.nanoTime();
        long cust = customers.create(Map.of(
                "customerKind", "business", "companyName", name));
        custIds.add(cust);
        String woNumber = "RPTID-WO-" + System.nanoTime();
        insert("INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, status, created_at)"
                + " VALUES (?, ?, ?, 'closed', '2026-07-15 10:00:00')",
                woNumber, shopId, cust);

        // numeric id filter still works; rows carry the name, never id.
        JsonNode byId = api("/api/v1/reports/cust-history",
                "customerId", String.valueOf(cust));
        assertEquals(1, byId.get("rows").size(),
                "one history row by numeric id");
        JsonNode row = byId.get("rows").get(0);
        assertFalse(row.has("customerId"),
                "row payload has no raw customer id");
        assertEquals(name, row.get("customerName").asText());
        assertEquals(woNumber, row.get("woNumber").asText());

        // the id is no longer visible on the report: a name search
        // (full and partial) must find the same history.
        JsonNode byName = api("/api/v1/reports/cust-history",
                "customerId", name);
        assertEquals(1, byName.get("rows").size(),
                "one history row by full name");
        assertEquals(woNumber,
                byName.get("rows").get(0).get("woNumber").asText());
        JsonNode byPartial = api("/api/v1/reports/cust-history",
                "customerId", name.substring(1, 5));
        assertEquals(1, byPartial.get("rows").size(),
                "one history row by partial name");

        // CSV leads with the name column and never the id.
        String csv = mvc.perform(get("/api/v1/reports/cust-history/csv")
                .param("customerId", String.valueOf(cust)))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(csv.startsWith("customerName,woNumber,"),
                "CSV leads with the customer name column");
        assertFalse(csv.contains("customerId"),
                "CSV has no raw id column");
    }

    @Test
    void viewPagesOfferNameSearchWhereIdsAreGone() throws Exception {
        // Customer History no longer shows ids: its criteria is a
        // name-or-id text input, not a numeric "Customer ID".
        String custHistory = mvc.perform(get("/reports/view/cust-history"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(custHistory.contains("name=\"customerId\""),
                "cust-history keeps the customer filter");
        assertFalse(custHistory.contains("Customer ID"),
                "cust-history no longer asks for a raw customer id");

        // Drill-down surfaces that link from id-carrying screens keep
        // their numeric customer-id filter.
        String woInvoice = mvc.perform(get("/reports/view/wo-invoice"))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(woInvoice.contains("Customer ID"),
                "wo-invoice keeps the numeric customer id filter");
    }

    @Test
    void arCustomerCriteriaAcceptIdOrName() throws Exception {
        // The AR customer filters resolve ids AND names in SQL, but the
        // criteria used to force a numeric "Customer ID" input.
        for (String id : List.of("ar-statements", "ar-aging-detail")) {
            String html = mvc.perform(get("/reports/view/" + id))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(html.contains("type=\"text\" name=\"customer\""),
                    id + " customer criteria is an id-or-name text input");
        }
    }
}

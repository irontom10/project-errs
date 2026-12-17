package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashMap;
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

/** Round-8 handoff (errs-r8-live-evidence): the legacy Customer Search
 *  results datasheet has THREE columns — Name | Company Name | Phone
 *  Number (errs-night-vm-city-results-direct.png). Round 7 collapsed
 *  it to Name + Phone because the effective-name behavior seemed to
 *  make the Company column redundant; the instruction is to restore
 *  the legacy column set while KEEPING the round-7 effective name in
 *  the Name column. The customerSearch row map already carries the
 *  raw company name (the estimate/reminder wizards render
 *  Company/Name from it — the contract this test pins). Fixtures are
 *  planted per-test and removed in cleanup (dev-profile multi-shop
 *  population), same pattern as MileagePromptShopScopingTest. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderCustomerGridTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    WorkOrderViewService view;

    private final List<Long> custIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long c : custIds) {
            try (var conn = ds.getConnection();
                 var ps = conn.prepareStatement(
                         "DELETE FROM customers WHERE customer_id = ?")) {
                ps.setLong(1, c);
                ps.executeUpdate();
            }
        }
    }

    private long businessCustomer(String company) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "business");
        f.put("companyName", company);
        f.put("firstName", "Bee");
        f.put("lastName", "Businessson");
        long id = customers.create(f);
        custIds.add(id);
        return id;
    }

    private long personCustomer(String first, String last) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", first);
        f.put("lastName", last);
        long id = customers.create(f);
        custIds.add(id);
        return id;
    }

    /** The results-table header row, in document order. */
    private static List<String> gridHeaders(String html) {
        int start = html.indexOf("<thead>");
        int end = html.indexOf("</thead>", start);
        assertTrue(start >= 0 && end > start,
                "new-WO page must render a results grid");
        String head = html.substring(start, end);
        List<String> cols = new ArrayList<>();
        int i = 0;
        while (true) {
            int a = head.indexOf("<th>", i);
            if (a < 0) break;
            int b = head.indexOf("</th>", a);
            cols.add(head.substring(a + 4, b).trim());
            i = b + 4;
        }
        return cols;
    }

    @Test
    void resultsGridHasThreeLegacyColumnsAndBothKinds()
            throws Exception {
        String tag = "R8G" + System.nanoTime();
        String company = tag + "-ACME";
        String personFirst = tag + "Pat";
        long biz = businessCustomer(company);
        long person = personCustomer(personFirst, tag + "Son");

        String html = mvc.perform(get("/workorders/new")
                .param("q", tag))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // THREE columns in the legacy order (vm/shots/custresults.png).
        assertEquals(List.of("Name", "Company Name", "Phone Number"),
                gridHeaders(html),
                "the customer grid must restore the legacy columns");

        // Round-7 effective name survives: the business row shows the
        // company as its Name; the person row shows first+last.
        assertTrue(html.contains(">" + company + "<"),
                "business effective name (company) must render");
        assertTrue(html.contains(">" + personFirst + " " + tag
                + "Son<"), "person effective name must render");
        // The Company Name column carries the raw company identity —
        // blank for the person (no company on file), the company for
        // the business.
        assertTrue(html.contains("<td>" + company + "</td>"),
                "business Company Name cell must carry the company");

        // Row-map contract shared with the estimate/reminder wizards:
        // name/company/first/last/phone all stay populated.
        List<Map<String, Object>> rows =
                view.customerSearch(tag, 50);
        Map<String, Object> bizRow = rows.stream()
                .filter(r -> r.get("id").equals(biz)).findFirst()
                .orElseThrow();
        assertEquals(company, bizRow.get("name"));
        assertEquals(company, bizRow.get("company"));
        assertEquals("Bee", bizRow.get("first"));
        Map<String, Object> personRow = rows.stream()
                .filter(r -> r.get("id").equals(person)).findFirst()
                .orElseThrow();
        assertEquals(personFirst + " " + tag + "Son",
                personRow.get("name"));
        assertEquals("", personRow.get("company"),
                "person customers keep the Company column blank");
        assertTrue(personRow.containsKey("first")
                && personRow.containsKey("last")
                && personRow.containsKey("phone"),
                "estimate/reminder row-map keys must stay");
    }
}

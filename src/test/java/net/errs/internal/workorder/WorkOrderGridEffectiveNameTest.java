package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * FIXES-WONEW handoff: the WO list grids (open/closed BASE rows and
 * the OpenTickets.CUSTOMER ticket grids) must show the EFFECTIVE
 * customer name — company-preferred
 * {@code COALESCE(NULLIF(company_name,''), TRIM(CONCAT(first,' ',last)))}
 * — consistent with customerSearch (round-7 item 1). Before the fix
 * they concatenated company + first + last, so business customers
 * showed their contact person appended to the company name.
 * Fixtures are planted per-test and removed in cleanup (dev-profile
 * multi-shop population), same pattern as WorkOrderWizardTaxDefaultsTest.
 */
@SpringBootTest
@ActiveProfiles("dev")
class WorkOrderGridEffectiveNameTest {

    @Autowired
    WorkOrderViewService view;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    EngineHolder engines;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long w : woIds) {
            exec("DELETE FROM work_orders WHERE work_order_id = ?", w);
        }
        for (long c : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", c);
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

    /** Business customer with BOTH company and a contact person: the
     *  effective name is the company, never the concatenation. */
    private long businessCustomerWithContact(String company) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "business");
        f.put("companyName", company);
        f.put("firstName", "Bea");
        f.put("lastName", "Contact");
        long id = customers.create(f);
        custIds.add(id);
        return id;
    }

    /** Person customer (no company): the effective name is
     *  first + last through the TRIM/NULLIF path. */
    private long personCustomer(String first, String last) {
        Map<String, String> f = new HashMap<>();
        f.put("customerKind", "person");
        f.put("firstName", first);
        f.put("lastName", last);
        long id = customers.create(f);
        custIds.add(id);
        return id;
    }

    private void woFor(long customerId) {
        long id = engines.engine().workOrders().createWo(
                "R8T" + System.nanoTime(), customerId, null, null,
                null, false, "grid effective-name probe", null, null);
        woIds.add(id);
    }

    @Test
    void businessCustomersShowTheCompanyNameInWoGrids() throws Exception {
        String company = "R8T-ACME-" + System.nanoTime();
        long cid = businessCustomerWithContact(company);
        woFor(cid);

        // Open-WO list rows (BASE): the customer column is the
        // company name alone — the contact person is NOT appended.
        boolean found = false;
        for (WorkOrderViewService.WoRow r : view.openList(company, 20)) {
            if (r.customerId() == cid) {
                found = true;
                assertEquals(company, r.customer(),
                        "BASE grid must show the effective name");
            }
        }
        assertTrue(found, "planted WO must appear in the open list");

        // Ticket grids (OpenTickets.CUSTOMER), shared with the
        // estimates ticket window.
        boolean inTickets = false;
        for (OpenTickets.Row r : view.tickets(company, "open", 1, 20,
                Map.of()).items()) {
            if (r.customerId() == cid) {
                inTickets = true;
                assertEquals(company, r.customer(),
                        "ticket grids must show the effective name");
            }
        }
        assertTrue(inTickets, "planted WO must appear in the ticket grid");
    }

    @Test
    void personCustomersShowFirstAndLastInWoGrids() throws Exception {
        long cid = personCustomer("R8TPat", "R8TPerson");
        woFor(cid);

        boolean found = false;
        for (WorkOrderViewService.WoRow r : view.openList("R8TPat", 20)) {
            if (r.customerId() == cid) {
                found = true;
                assertEquals("R8TPat R8TPerson", r.customer(),
                        "person customers keep first+last as the"
                        + " effective name");
            }
        }
        assertTrue(found, "planted WO must appear in the open list");
    }
}

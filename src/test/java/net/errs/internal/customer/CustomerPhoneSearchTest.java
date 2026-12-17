package net.errs.internal.customer;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Round-8 parity D: legacy frmCustomerSearchHistory ("Find Customer
 *  to View History", corpus 14775) filters customers by Company Name /
 *  Last Name / PhoneNumber fragments (corpus 82024, 83200, 84186:
 *  CompanyName Like, ContactLastName Like, PhoneNumber Like). The
 *  ERRS customer list general search covers company/name; the phone
 *  fragment closes the last legacy field. Fixtures are planted
 *  per-test and removed in cleanup. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CustomerPhoneSearchTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;

    private final String run = String.valueOf(
            System.nanoTime() % 10000000L);
    private final List<Long> custIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : custIds) {
            exec("DELETE FROM customer_contacts WHERE customer_id = ?", id);
            exec("DELETE FROM customers WHERE customer_id = ?", id);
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

    private long plantCustomerWithPhone() {
        long cid = customers.create(Map.of(
                "customerKind", "person",
                "firstName", "Ph" + run, "lastName", "PhoneProbe"));
        custIds.add(cid);
        customers.addContact(cid, Map.of(
                "name", "Phone Probe Contact",
                "phone", "555" + run,
                "primary", "true"));
        return cid;
    }

    @Test
    void phoneFragmentFindsTheCustomer() {
        long cid = plantCustomerWithPhone();
        String phone = "555" + run;

        assertTrue(customers.list(phone, "last", 0, 50).stream()
                .anyMatch(r -> r.id() == cid),
                "the list query matches the contact phone fragment");
        assertTrue(customers.gridPage(phone, 1, 50, Map.of()).items()
                .stream().anyMatch(r -> r.id() == cid),
                "the shared grid query matches the contact phone fragment");
    }

    @Test
    void listPageRendersPhoneMatches() throws Exception {
        long cid = plantCustomerWithPhone();
        String phone = "555" + run;

        String html = mvc.perform(get("/customers").param("q", phone))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(html.contains("/customers/" + cid),
                "the matched customer renders a detail link on the list");
    }

    @Test
    void nameFragmentStillMatches() {
        long cid = plantCustomerWithPhone();
        assertTrue(customers.list("PhoneProbe", "last", 0, 50).stream()
                .anyMatch(r -> r.id() == cid),
                "the legacy name fragment path is unchanged");
    }
}

package net.errs.internal.customer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Child deletes are scoped to the parent customer in the URL: a
 *  mismatched parent id must 404 and leave the row alone (regression:
 *  the parent segment was accepted and discarded, so any customer's
 *  contact/address could be deleted through another's URL). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CustomerChildDeleteTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    CustomerService customers;

    private long[] twoCustomersWithChild(String kind) {
        long a = customers.create(Map.of(
                "customerKind", "person", "lastName", "Child"
                        + kind + "A"));
        long b = customers.create(Map.of(
                "customerKind", "person", "lastName", "Child"
                        + kind + "B"));
        if ("contact".equals(kind)) {
            customers.addContact(a, Map.of("name", "Scoped Contact"));
            return new long[] { a, b,
                    (Long) customers.contacts(a).get(0).get("id") };
        }
        customers.addAddress(a, Map.of(
                "kind", "billing", "line1", "1 Scoped Way"));
        return new long[] { a, b,
                (Long) customers.addresses(a).get(0).get("id") };
    }

    @Test
    void apiContactDeleteIsScopedToParentCustomer() throws Exception {
        long[] t = twoCustomersWithChild("contact");
        mvc.perform(delete("/api/v1/customers/" + t[1]
                + "/contacts/" + t[2]))
                .andExpect(status().isNotFound());
        assertEquals(1, customers.contacts(t[0]).size());
        mvc.perform(delete("/api/v1/customers/" + t[0]
                + "/contacts/" + t[2]))
                .andExpect(status().isOk());
        assertEquals(0, customers.contacts(t[0]).size());
    }

    @Test
    void apiAddressDeleteIsScopedToParentCustomer() throws Exception {
        long[] t = twoCustomersWithChild("address");
        mvc.perform(delete("/api/v1/customers/" + t[1]
                + "/addresses/" + t[2]))
                .andExpect(status().isNotFound());
        assertEquals(1, customers.addresses(t[0]).size());
        mvc.perform(delete("/api/v1/customers/" + t[0]
                + "/addresses/" + t[2]))
                .andExpect(status().isOk());
        assertEquals(0, customers.addresses(t[0]).size());
    }

    @Test
    void pageDeleteRoutesRespectTheParentCustomer() throws Exception {
        long[] t = twoCustomersWithChild("contact");
        mvc.perform(post("/customers/" + t[1] + "/contacts/" + t[2]
                + "/delete"))
                .andExpect(status().isNotFound());
        assertEquals(1, customers.contacts(t[0]).size());
        mvc.perform(post("/customers/" + t[0] + "/contacts/" + t[2]
                + "/delete"))
                .andExpect(status().is3xxRedirection());
        assertEquals(0, customers.contacts(t[0]).size());
    }
}

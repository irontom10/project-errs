package net.errs.internal.customer;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * frmCustomerAltSub page surface (round-8 wave G): the customer detail
 * renders the alternate-contact variant from customer_alts (legacy
 * qryCustomersAltCustomer datasheet: alt CompanyName / Name /
 * PhoneNumber). Fixtures plant into the dev store and delete in
 * @AfterEach; nothing asserts against ambient rows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class CustomerAltDetailPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    private long customerId;
    private long altId;

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            if (altId != 0) {
                EngineDb.exec(c, "DELETE FROM customer_alts"
                        + " WHERE alt_id = ?", altId);
            }
            if (customerId != 0) {
                EngineDb.exec(c, "DELETE FROM customers"
                        + " WHERE customer_id = ?", customerId);
            }
        }
    }

    @Test
    void detailPageRendersTheAlternateContactVariant() throws Exception {
        String tag = java.util.UUID.randomUUID().toString()
                .substring(0, 8);
        try (Connection c = ds.getConnection()) {
            customerId = EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", "ALT-PAGE " + tag);
            altId = EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_alts (customer_id,"
                    + " company_name, contact_first_name,"
                    + " contact_last_name, phone_number) VALUES (?, ?, ?,"
                    + " ?, ?)", customerId, "ALT CO " + tag, "Chief",
                    "Sullivan", "2293193454");
        }

        var res = mvc.perform(get("/customers/" + customerId))
                .andExpect(status().isOk()).andReturn();
        String html = res.getResponse().getContentAsString();
        assertTrue(html.contains("Alternate Company"),
                "the detail page carries the frmCustomerAltSub section");
        assertTrue(html.contains("ALT CO " + tag),
                "the alt company name renders");
        assertTrue(html.contains("Chief Sullivan"),
                "Name = ContactFirstName & \" \" & ContactLastName");
        assertTrue(html.contains("2293193454"),
                "the alt phone number renders");
    }

    @Test
    void detailPageEmptyStateRenders() throws Exception {
        String tag = java.util.UUID.randomUUID().toString()
                .substring(0, 8);
        try (Connection c = ds.getConnection()) {
            customerId = EngineDb.insertReturnKey(c,
                    "INSERT INTO customers (customer_kind, company_name)"
                    + " VALUES ('business', ?)", "ALT-EMPTY " + tag);
        }
        var res = mvc.perform(get("/customers/" + customerId))
                .andExpect(status().isOk()).andReturn();
        assertTrue(res.getResponse().getContentAsString()
                .contains("No alternate contacts."),
                "the empty variant state renders");
    }
}
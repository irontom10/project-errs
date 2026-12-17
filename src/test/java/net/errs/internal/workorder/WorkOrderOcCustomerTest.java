package net.errs.internal.workorder;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Round-8 parity: legacy frmOCCustomerAdd / frmOCCustomerEdit
 * (corpus 2645-2651 + 115771: ccboTypeID / ccboSourceID dropdowns,
 * OCCustomerID context). The OC dialog reuses the generic customer
 * field set — the field-level dump is not in the corpus — plus the
 * evidenced legacy type/source selects; create/update delegate to
 * CustomerService (read-only reuse of the customers package).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderOcCustomerTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;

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

    private long plantOc(String tag, String type, String source)
            throws Exception {
        long id = customers.create(java.util.Map.of(
                "customerKind", "business",
                "companyName", "R8OC" + tag,
                "customerType", type,
                "customerSource", source));
        custIds.add(id);
        return id;
    }

    private String column(long id, String col) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + col + " FROM customers"
                     + " WHERE customer_id = ?")) {
            ps.setLong(1, id);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "customer " + id + " missing");
                return rs.getString(1);
            }
        }
    }

    @Test
    void ocAddDialogRendersTheLegacyDropdowns() throws Exception {
        mvc.perform(get("/workorders/oc/customers/new"))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/oc-customer"))
                .andExpect(content().string(containsString("Add OC Customer")))
                .andExpect(content().string(containsString("Customer Type")))
                .andExpect(content().string(containsString("Customer Source")))
                // legacy tblCustomerTypes / tblSourceofCustomer rows
                .andExpect(content().string(containsString("Charge Account")))
                .andExpect(content().string(containsString("Wholesale")))
                .andExpect(content().string(containsString("Newspaper Flyer")))
                .andExpect(content().string(containsString("Walk-In")))
                .andExpect(content().string(containsString("(none)")));
    }

    @Test
    void ocCreatePersistsTypeAndSourceAndReturnsToOc() throws Exception {
        mvc.perform(post("/workorders/oc/customers")
                        .param("customerKind", "business")
                        .param("companyName", "R8OCNW")
                        .param("customerType", "Wholesale")
                        .param("customerSource", "Referral"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=counter"));
        long id = -1;
        try (Connection c = ds.getConnection();
             java.sql.Statement s = c.createStatement();
             java.sql.ResultSet rs = s.executeQuery(
                     "SELECT customer_id FROM customers"
                     + " WHERE company_name = 'R8OCNW'")) {
            assertTrue(rs.next(), "created OC customer missing");
            id = rs.getLong(1);
        }
        custIds.add(id);
        assertEquals("Wholesale", column(id, "customer_type"));
        assertEquals("Referral", column(id, "customer_source"));
    }

    @Test
    void ocEditPrefillsAndUpdatesTypeAndSource() throws Exception {
        long id = plantOc("ED", "Charge Account", "Catalog");
        String html = mvc.perform(get("/workorders/oc/customers/" + id))
                .andExpect(status().isOk())
                .andExpect(view().name("internal/pages/workorder/oc-customer"))
                .andExpect(model().attributeExists("customer"))
                .andExpect(content().string(containsString("Edit OC Customer")))
                .andExpect(content().string(containsString("R8OCED")))
                .andExpect(content().string(
                        containsString("selected=\"selected\">Charge Account")))
                .andExpect(content().string(
                        containsString("selected=\"selected\">Catalog")))
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("/workorders/oc/customers/" + id),
                "edit form must post back to the OC edit route");
        mvc.perform(post("/workorders/oc/customers/" + id)
                        .param("customerKind", "business")
                        .param("companyName", "R8OCED")
                        .param("customerType", "Retail")
                        .param("customerSource", "Walk-In"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/workorders/tickets?tab=counter"));
        assertEquals("Retail", column(id, "customer_type"));
        assertEquals("Walk-In", column(id, "customer_source"));
    }

    @Test
    void ocEditUnknownKeepsThe404Contract() throws Exception {
        mvc.perform(get("/workorders/oc/customers/999999999"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "NotFound"));
    }

    @Test
    void counterToolbarOpensTheOcDialog() throws Exception {
        mvc.perform(get("/workorders/tickets?tab=counter"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("/workorders/oc/customers/new")))
                .andExpect(content().string(containsString("Add OC Customer")));
    }
}

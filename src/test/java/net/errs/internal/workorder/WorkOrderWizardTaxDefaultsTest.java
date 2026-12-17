package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Round 7 item 3: the new-WO wizard form no longer carries the
 *  technician / tax-rate / tax-exempt fields, so the POST defaults
 *  must land the same values the removed fields defaulted to.
 *  An ABSENT taxExempt inherits the customer's exempt status (the
 *  wizard's old defaultTaxExempt pre-selection, now server-side —
 *  the imported history confirms the inheritance); a SUBMITTED
 *  value still wins. Fixtures are planted per-test and removed in
 *  cleanup (dev-profile multi-shop population). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderWizardTaxDefaultsTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;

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

    private long customer(String tag, boolean exempt) {
        Map<String, String> f = new HashMap<>(Map.of(
                "customerKind", "business",
                "companyName", "R7T-" + tag + "-" + System.nanoTime()));
        f.put("taxExempt", String.valueOf(exempt));
        long id = customers.create(f);
        custIds.add(id);
        return id;
    }

    /** Creates a WO through the page form (no woNumber/taxRate/
     *  taxExempt/employeeId unless passed) and returns the id from
     *  the redirect. */
    private long createWo(long customerId, String... extra)
            throws Exception {
        var req = post("/workorders")
                .param("customerId", String.valueOf(customerId));
        for (int i = 0; i + 1 < extra.length; i += 2) {
            req.param(extra[i], extra[i + 1]);
        }
        String url = mvc.perform(req)
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        long id = Long.parseLong(url.substring(url.lastIndexOf('/') + 1));
        woIds.add(id);
        return id;
    }

    private Map<String, Object> woRow(long woId) throws Exception {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryRow(c,
                    "SELECT sales_tax_rate, tax_exempt,"
                    + " assigned_employee_id FROM work_orders"
                    + " WHERE work_order_id = ?", woId);
        }
    }

    private static boolean exempt(Map<String, Object> row) {
        Object v = row.get("tax_exempt");
        return v instanceof Boolean b ? b
                : ((Number) v).intValue() != 0;
    }

    @Test
    void absentTaxExemptInheritsTheCustomerStatus() throws Exception {
        long exemptCust = customer("EX", true);
        assertTrue(exempt(woRow(createWo(exemptCust))),
                "exempt customer + absent taxExempt must create an"
                + " exempt WO (the removed select pre-selected it)");

        long plainCust = customer("PL", false);
        assertEquals(false, exempt(woRow(createWo(plainCust))),
                "non-exempt customer + absent taxExempt stays exempt=false");
    }

    @Test
    void submittedTaxExemptOverridesTheCustomerStatus() throws Exception {
        long exemptCust = customer("OV", true);
        assertEquals(false,
                exempt(woRow(createWo(exemptCust,
                        "taxExempt", "false"))),
                "an explicit taxExempt=false must beat the inherited"
                + " exemption (detail Edit dialog semantics)");
    }

    /** FIXES-WONEW handoff: the tax-exempt inheritance lookup must
     *  not pre-empt the engine's requireRef. A nonexistent customerId
     *  keeps the canonical 400 Validation contract (the engine path),
     *  not the lookup's 404 NotFound. */
    @Test
    void nonexistentCustomerKeepsTheValidation400Contract() throws Exception {
        mvc.perform(post("/workorders").param("customerId", "999999999"))
                .andExpect(status().isBadRequest())
                .andExpect(view().name("internal/pages/home/error"))
                .andExpect(model().attribute("kind", "Validation"));
        // An explicit taxExempt never reaches the lookup: same class.
        mvc.perform(post("/workorders").param("customerId", "999999999")
                        .param("taxExempt", "false"))
                .andExpect(status().isBadRequest())
                .andExpect(model().attribute("kind", "Validation"));
    }

    @Test
    void removedFieldsLandTheServiceDefaults() throws Exception {
        Map<String, Object> row =
                woRow(createWo(customer("DF", false)));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                (BigDecimal) row.get("sales_tax_rate")),
                "absent tax rate defaults to 0");
        assertNull(row.get("assigned_employee_id"),
                "absent technician leaves the WO unassigned");
    }
}
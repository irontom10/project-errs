package net.errs.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.workorder.WorkOrderViewService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Round-8 item 4 (PARITY-ACCOUNTING HANDOFF): the WO detail terms
 *  select derived its list from DISTINCT invoices.payment_terms; the
 *  shop now MAINTAINS the list (legacy frmPaymentTypes over
 *  tblTypeofPayment, shop_preferences key paymentTermsList — no
 *  migration in this lane). The maintained list is the source of
 *  truth once non-empty; the invoice-derived terms stay the fallback,
 *  and the {code} row contract + the "13" AR gate are untouched.
 *  Rename/delete never rewrite invoice history (delete-safety: the
 *  page shows per-code usage). The test owns the paymentTermsList key
 *  for shop 363 and removes it in cleanup. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PaymentTypesTest {

    private static final long SHOP = 363L;
    private static final String KEY = "paymentTermsList";

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    PaymentTypesService types;
    @Autowired
    WorkOrderViewService view;

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM shop_preferences WHERE shop_id = ?"
                     + " AND pref_key = ?")) {
            ps.setLong(1, SHOP);
            ps.setString(2, KEY);
            ps.executeUpdate();
        }
    }

    private List<String> codes() {
        return view.terms().stream().map(m -> (String) m.get("code"))
                .toList();
    }

    private long invoiceCount(String term) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM invoices WHERE shop_id = ?"
                     + " AND payment_terms = ?")) {
            ps.setLong(1, SHOP);
            ps.setString(2, term);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void emptyListFallsBackToInvoiceDerivedTerms() throws Exception {
        // Baseline: no maintained list -> the derived terms rule,
        // exactly the pre-fix behavior (shop 363 invoices carry 13).
        assertEquals(types.invoiceTerms(), codes());
        assertTrue(types.invoiceTerms().contains("13"),
                "the dev population invoices term 13");
        assertTrue(invoiceCount("13") > 0);

        // The maintenance page renders (orphan legacy form, hung off
        // the WO detail terms select).
        String html = mvc.perform(get("/accounting/payment-types"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("Add a payment term"));
        assertTrue(html.contains("Terms seen on invoices"));
    }

    @Test
    void addRenameDeleteMaintainTheSelectList() throws Exception {
        // Add: the maintained list becomes the source of truth.
        mvc.perform(post("/accounting/payment-types")
                .param("code", "R8PT-30"))
                .andExpect(status().is3xxRedirection());
        assertEquals(List.of("R8PT-30"), types.list());
        assertEquals(List.of("R8PT-30"), codes(),
                "the maintained list replaces the derived fallback");

        mvc.perform(post("/accounting/payment-types")
                .param("code", "R8PT-N30"))
                .andExpect(status().is3xxRedirection());
        assertEquals(List.of("R8PT-30", "R8PT-N30"), types.list());

        // Validation: duplicate / blank / over-width / separator.
        mvc.perform(post("/accounting/payment-types")
                .param("code", "R8PT-30"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/accounting/payment-types")
                .param("code", "   "))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/accounting/payment-types")
                .param("code", "x".repeat(51)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/accounting/payment-types")
                .param("code", "a|b"))
                .andExpect(status().isBadRequest());
        assertEquals(2, types.list().size(), "rejected adds changed nothing");

        // The page shows the maintained terms with usage counts and
        // the default marker column.
        String html = mvc.perform(get("/accounting/payment-types"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("R8PT-30"));
        assertTrue(html.contains("R8PT-N30"));

        // Rename in place; invoices keep the old value (history
        // untouched — delete-safety evidence).
        mvc.perform(post("/accounting/payment-types/1")
                .param("code", "R8PT-60"))
                .andExpect(status().is3xxRedirection());
        assertEquals(List.of("R8PT-30", "R8PT-60"), types.list());
        assertTrue(invoiceCount("13") > 0,
                "invoice history is never rewritten");
        mvc.perform(post("/accounting/payment-types/9")
                .param("code", "R8PT-70"))
                .andExpect(status().isNotFound());

        // Delete: list shrinks; emptying it restores the fallback.
        mvc.perform(post("/accounting/payment-types/0/delete"))
                .andExpect(status().is3xxRedirection());
        assertEquals(List.of("R8PT-60"), types.list());
        mvc.perform(post("/accounting/payment-types/0/delete"))
                .andExpect(status().is3xxRedirection());
        assertTrue(types.list().isEmpty());
        assertEquals(types.invoiceTerms(), codes(),
                "an empty maintained list restores the derived fallback");

        // Usage map covers the derived terms.
        Map<String, Long> usage = types.usage();
        assertEquals(invoiceCount("13"), usage.get("13"));
    }
}

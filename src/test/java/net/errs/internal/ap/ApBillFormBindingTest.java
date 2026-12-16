package net.errs.internal.ap;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** AP bill/payment form input binding: partial line-field posts must
 *  bind by the widest submitted row list (QA-6/F8 typed binding,
 *  F9-family). Before the fix a line row present in one field only
 *  raised an NPE 500 (null list deref) or was dropped entirely
 *  (empty single value binds to an empty list), and a garbage
 *  payment amount raised a raw NumberFormatException 500. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ApBillFormBindingTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    /** First vendor of the dev shop; vendors are global (no
     *  shop_id), and the probes below all fail before any write,
     *  so no fixture cleanup is needed. */
    private long vendor() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT vendor_id FROM vendors"
                     + " ORDER BY vendor_id LIMIT 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "dev shop needs one vendor");
                return rs.getLong(1);
            }
        }
    }

    @Test
    void unknownPartLineIsValidationNotInvariant() throws Exception {
        String body = mvc.perform(post("/ap/bills")
                .param("vendorId", String.valueOf(vendor()))
                .param("invoiceNumber", "QA8BIND-1")
                .param("billDate", "2026-12-16")
                .param("linePartNumber", "ZZZNOMATCH"))
                .andExpect(status().isBadRequest()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(body.contains("unknown part number"),
                "the part-only line must reach part resolution: "
                + body);
    }

    @Test
    void descriptionOnlyRowBindsWhenPartListAbsent() throws Exception {
        String body = mvc.perform(post("/ap/bills")
                .param("vendorId", String.valueOf(vendor()))
                .param("invoiceNumber", "QA8BIND-2")
                .param("billDate", "2026-12-16")
                .param("lineDescription", "QA8 free line")
                .param("lineQuantity", "0"))
                .andExpect(status().isBadRequest()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(body.contains("quantity must be"),
                "the row must bind from the widest submitted list: "
                + body);
    }

    @Test
    void garbagePaymentAmountIsValidation() throws Exception {
        String body = mvc.perform(post("/ap/payments")
                .param("vendorId", String.valueOf(vendor()))
                .param("amount", "abc")
                .param("method", "CHECK")
                .param("paidAt", "2026-12-16")
                .param("reference", "QA8BIND-" + System.nanoTime()))
                .andExpect(status().isBadRequest()).andReturn()
                .getResponse().getContentAsString();
        assertTrue(body.contains("invalid monetary value"),
                "the amount must parse as a Validation: " + body);
    }
}

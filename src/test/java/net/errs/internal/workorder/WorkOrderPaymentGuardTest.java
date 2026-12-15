package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * WO payment over-allocation guard (QA fix-wo item 1): posting a
 * payment above the WO invoice's remaining balance used to escape as
 * ErrsException$Invariant (500) from ArService.allocateOne. The
 * controller pre-checks the balance and answers Validation (400) with
 * the balance context. An in-balance payment still posts (302).
 * Fixtures are self-cleaning (campaign: self-cleaning fixtures).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WorkOrderPaymentGuardTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    javax.sql.DataSource ds;

    private long anyCustomer() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT MIN(customer_id) FROM customers");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /** WO + issued invoice (total 100) + 60.00 allocation: balance 40. */
    private long[] fixture(String run) throws Exception {
        long customer = anyCustomer();
        long wo;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO work_orders (work_order_number, shop_id,"
                     + " customer_id, status) VALUES (?, 363, ?,"
                     + " 'invoiced')",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "Guard WO " + run);
            ps.setLong(2, customer);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                wo = keys.getLong(1);
            }
        }
        long invoice;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO invoices (shop_id, customer_id,"
                     + " work_order_id, invoice_number, status,"
                     + " total_amount) VALUES (363, ?, ?, ?,"
                     + " 'issued', 100.00)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, customer);
            ps.setLong(2, wo);
            ps.setString(3, "Guard INV " + run);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                invoice = keys.getLong(1);
            }
        }
        long payment;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO customer_payments (shop_id, customer_id,"
                     + " payment_method, amount, received_at, reference)"
                     + " VALUES (363, ?, 'CHECK', 60.00, NOW(6), ?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, customer);
            ps.setString(2, "GUARD-" + run);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                payment = keys.getLong(1);
            }
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO customer_payment_allocations"
                     + " (customer_payment_id, invoice_id, customer_id,"
                     + " amount) VALUES (?, ?, ?, 60.00)")) {
            ps.setLong(1, payment);
            ps.setLong(2, invoice);
            ps.setLong(3, customer);
            ps.executeUpdate();
        }
        return new long[]{wo, invoice, payment};
    }

    private void cleanup(long[] f, String run, String checkNumber)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE l FROM journal_lines l"
                    + " JOIN journal_entries e"
                    + " ON e.journal_entry_id = l.journal_entry_id"
                    + " WHERE e.source_reference = ?")) {
                ps.setString(1, "PAYMENT-" + checkNumber);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM journal_entries WHERE source_reference = ?")) {
                ps.setString(1, "PAYMENT-" + checkNumber);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE a FROM customer_payment_allocations a"
                    + " JOIN invoices i ON i.invoice_id = a.invoice_id"
                    + " WHERE i.work_order_id = ?")) {
                ps.setLong(1, f[0]);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE a FROM customer_payment_allocations a"
                    + " JOIN customer_payments p"
                    + " ON p.customer_payment_id = a.customer_payment_id"
                    + " WHERE p.reference = ?")) {
                ps.setString(1, "GUARD-" + run);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM customer_payments WHERE reference = ?")) {
                ps.setString(1, "GUARD-" + run);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM invoices WHERE work_order_id = ?")) {
                ps.setLong(1, f[0]);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM work_orders WHERE work_order_id = ?")) {
                ps.setLong(1, f[0]);
                ps.executeUpdate();
            }
        }
    }

    @Test
    void overBalancePaymentIsValidationNotInvariant() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long[] f = fixture(run);
        String check = "GUARD-OVER-" + run;
        try {
            var res = mvc.perform(post("/workorders/" + f[0] + "/payment")
                            .param("checkNumber", check)
                            .param("payment1", "50.00"))
                    .andExpect(status().isBadRequest())
                    .andReturn();
            // The 400 must carry the balance context, not a 500 stack.
            String body = res.getResponse().getContentAsString();
            assertTrue(body.contains("exceeds remaining balance")
                            || res.getResponse().getErrorMessage() != null,
                    "the response must explain the balance breach");
        } finally {
            cleanup(f, run, check);
        }
    }

    @Test
    void inBalancePaymentStillPosts() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long[] f = fixture(run);
        String check = "GUARD-OK-" + run;
        try {
            mvc.perform(post("/workorders/" + f[0] + "/payment")
                            .param("checkNumber", check)
                            .param("payment1", "40.00"))
                    .andExpect(status().is3xxRedirection());
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "SELECT status, (SELECT COALESCE(SUM(amount), 0)"
                         + " FROM customer_payment_allocations"
                         + " WHERE invoice_id = i.invoice_id)"
                         + " FROM invoices i WHERE invoice_id = ?")) {
                ps.setLong(1, f[1]);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("paid", rs.getString(1),
                            "the invoice must close at full allocation");
                    assertEquals(0, new java.math.BigDecimal("100.00")
                            .compareTo(rs.getBigDecimal(2)));
                }
            }
        } finally {
            cleanup(f, run, check);
        }
    }
}

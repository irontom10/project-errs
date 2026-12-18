package net.errs.internal.customer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import javax.sql.DataSource;
import net.errs.engine.EngineDb;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * frmCustomerAltSub parity (round-8 wave G): the alternate-customer
 * contact variant over the 0023 customer_alts table. Legacy shape
 * (kb/03-db-schema-raw.sql:263-272; snap20 rows for customers 1396 /
 * 1410): alt CompanyName, ContactFirstName + ContactLastName (the
 * qryCustomersAltCustomer datasheet concatenates them as Name over the
 * primary customer's Address/CSZ/WorkPhone), PhoneNumber. Fixtures are
 * planted per test and deleted in @AfterEach.
 */
class CustomerAltSurfaceTest {

    private Env env;
    private Handles h;
    private DataSource ds;
    private CustomerService customers;

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        ds = TestEnv.dataSource();
        customers = new CustomerService(ds);
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM customer_alts"
                    + " WHERE customer_id = ?", h.customerId());
        }
        TestEnv.closeAll(env);
    }

    private void alt(long customerId, String company, String first,
            String last, String phone) throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO customer_alts (customer_id,"
                    + " company_name, contact_first_name,"
                    + " contact_last_name, phone_number)"
                    + " VALUES (?, ?, ?, ?, ?)",
                    customerId, company, first, last, phone);
        }
    }

    @Test
    void altsSurfaceTheLegacyVariantShape() throws Exception {
        // snap20 row 1 shape: no company name (Chief Sullivan).
        alt(h.customerId(), null, "Chief", "Sullivan", "2293193454");
        alt(h.customerId(), "ALTERNATE COMPANY NAME",
                "ALTERNATE FIRST NAME", "ALTERNATE LAST NAME",
                "6666666666");

        var alts = customers.alts(h.customerId());
        assertEquals(2, alts.size(), "both alts surface");
        var chief = alts.stream()
                .filter(a -> "Chief Sullivan".equals(a.get("name")))
                .findFirst().orElseThrow();
        assertEquals("", chief.get("company"),
                "the alt company name is optional (snap20 row 1)");
        assertEquals("2293193454", chief.get("phone"));
        var altCo = alts.stream()
                .filter(a -> "ALTERNATE COMPANY NAME"
                        .equals(a.get("company")))
                .findFirst().orElseThrow();
        assertEquals("ALTERNATE FIRST NAME ALTERNATE LAST NAME",
                altCo.get("name"),
                "Name = ContactFirstName & \" \" & ContactLastName");
        assertEquals("6666666666", altCo.get("phone"));
        assertNull(altCo.get("vehicleId"),
                "no vehicle on these fixtures");
    }

    @Test
    void emptyStateHasNoAlts() {
        assertTrue(customers.alts(h.customerId()).isEmpty(),
                "a customer without alts renders the empty state");
    }
}
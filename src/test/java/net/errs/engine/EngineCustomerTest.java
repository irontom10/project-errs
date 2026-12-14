package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.Map;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.vehicle.VehicleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Customer + Vehicle module: master-data CRUD, validation, ownership
 * links, engine-owned balance read, and read access to imported
 * historical rows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineCustomerTest {

    @Autowired
    CustomerService customers;
    @Autowired
    VehicleService vehicles;
    @Autowired
    javax.sql.DataSource ds;

    @Autowired
    net.errs.common.web.ShopContext shopContext;

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    private net.errs.common.engine.EngineHolder engineHolder() {
        return new net.errs.common.engine.EngineHolder(ds,
                new net.errs.common.web.ShopContext(ds, shopContext.shopId()),
                new org.springframework.core.env.StandardEnvironment(),
                "REJECT", "ON_GROSS");
    }

    @Test
    void createListAndEditCustomer() throws Exception {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "ENGINE TEST CUSTOMER " + System.nanoTime(),
                "lastName", "Testson"));
        assertTrue(id > 0);
        var row = customers.get(id);
        assertEquals("business", row.kind());
        assertEquals("Testson", row.last());

        customers.update(id, Map.of(
                "customerKind", "business",
                "companyName", row.company(),
                "lastName", "TestsonEdits",
                "creditLimit", "500.00",
                "taxExempt", "false"));
        assertEquals("500.00", customers.get(id).creditLimit());
    }

    @Test
    void blankCustomerRejected() {
        assertThrows(ErrsException.Validation.class,
                () -> customers.create(Map.of(
                        "customerKind", "person",
                        "companyName", "  ",
                        "firstName", "",
                        "lastName", "")));
    }

    @Test
    void contactsAndAddressesLifecycle() {
        long id = customers.create(Map.of(
                "customerKind", "person", "lastName", "Contactee",
                "firstName", "Cy"));
        customers.addContact(id, Map.of("name", "Primary Contact",
                "phone", "555-0100", "primary", "true"));
        customers.addAddress(id, Map.of("kind", "billing",
                "line1", "1 Test Way", "city", "Testville"));
        assertEquals(1, customers.contacts(id).size());
        assertEquals(1, customers.addresses(id).size());
        long contactId = (Long) customers.contacts(id).get(0).get("id");
        long addressId = (Long) customers.addresses(id).get(0).get("id");
        customers.deleteContact(contactId);
        customers.deleteAddress(addressId);
        assertEquals(0, customers.contacts(id).size());
        assertEquals(0, customers.addresses(id).size());
    }

    @Test
    void badAddressKindRejected() {
        long id = customers.create(Map.of(
                "customerKind", "person", "lastName", "Addr"));
        assertThrows(ErrsException.Validation.class,
                () -> customers.addAddress(id,
                        Map.of("kind", "parking", "line1", "x")));
    }

    @Test
    void vehicleLifecycleWithOwnershipLinks() {
        long cust = customers.create(Map.of(
                "customerKind", "person", "lastName", "Owner",
                "firstName", "Op"));
        long veh = vehicles.create(Map.of(
                "kind", "vehicle", "vin", "TESTVIN" + System.nanoTime(),
                "make", "Testmake", "model", "Testmodel", "year", "2001"));
        vehicles.addLink(veh, cust, "owner", "2000-01-01", null);
        assertEquals(1, vehicles.byCustomer(cust, 0, 10).size());
        long linkId = (Long) vehicles.links(veh).get(0).get("id");
        vehicles.endLink(linkId, "2024-12-31");
        // ended link no longer counts as current owner
        assertEquals(0, vehicles.byCustomer(cust, 0, 10).size());
        assertThrows(ErrsException.Validation.class,
                () -> vehicles.addLink(veh, cust, "renter", null, null));
        assertThrows(ErrsException.Validation.class,
                () -> vehicles.create(Map.of("kind", "vehicle",
                        "vin", "", "unitNumber", "", "serialNumber", "")));
    }

    @Test
    void apiEndpointsWork() throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "customerKind", "person", "lastName", "ApiCustomer"));
        mvc.perform(post("/api/v1/customers")
                .contentType("application/json").content(body))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/customers?q=ApiCustomer"))
                .andExpect(status().isOk());
    }

    @Test
    void importedHistoricalRowsReadable() throws Exception {
        // the configured shop holds replay/imported history: read-only
        // access works (shop id is configuration, never hardcoded)
        var rows = customers.list("", null, 0, 5);
        assertTrue(rows.size() <= 5);
        // balance comes from the engine, never recomputed in the module
        if (!rows.isEmpty()) {
            long id = rows.get(0).id();
            net.errs.common.engine.EngineHolder holder = engineHolder();
            var balance = holder.engine().readTx(
                    c -> holder.engine().ar().customerBalance(c, id));
            assertTrue(balance != null);
        }
    }
}
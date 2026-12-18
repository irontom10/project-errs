package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.internal.customer.CustomerService;
import net.errs.internal.vehicle.VehicleService;
import org.junit.jupiter.api.AfterEach;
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

    private final List<Long> plantedCustomers = new ArrayList<>();
    private final List<Long> plantedAssets = new ArrayList<>();

    @AfterEach
    void closeFixtures() throws Exception {
        // fx-fix-fixture-hygiene: every customer this class planted
        // (plus the ApiCustomer row created through MockMvc — its
        // name is this class's own) and the ownership-link vehicle.
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM asset_customer_links WHERE"
                    + " customer_id IN (SELECT customer_id FROM customers"
                    + " WHERE last_name = 'ApiCustomer')");
            EngineDb.exec(c, "DELETE FROM customers WHERE last_name ="
                    + " 'ApiCustomer'");
            for (long a : plantedAssets) {
                EngineDb.exec(c, "DELETE FROM asset_customer_links"
                        + " WHERE asset_id = ?", a);
                EngineDb.exec(c, "DELETE FROM assets WHERE asset_id = ?",
                        a);
            }
            plantedAssets.clear();
        }
        TestEnv.deleteCustomerFixtures(ds, plantedCustomers.stream()
                .mapToLong(Long::longValue).toArray());
        plantedCustomers.clear();
    }

    private net.errs.engine.EngineHolder engineHolder() {
        return new net.errs.engine.EngineHolder(ds,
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
        plantedCustomers.add(id);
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
        plantedCustomers.add(id);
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
        plantedCustomers.add(id);
        assertThrows(ErrsException.Validation.class,
                () -> customers.addAddress(id,
                        Map.of("kind", "parking", "line1", "x")));
    }

    /** QA-7 round: edge validation on the customer-detail write paths —
     *  nonexistent parent (FK 500), garbage customerSince
     *  (IllegalArgumentException 500), and overlong text at the column
     *  widths (raw truncation errors 500). All 400 now; exactly-at-
     *  width stays accepted. */
    @Test
    void detailWritePathsRejectGarbageAtTheEdge() {
        // F7-family: contacts/addresses on a nonexistent customer
        assertThrows(ErrsException.Validation.class,
                () -> customers.addContact(999_999_999L,
                        Map.of("name", "QA7 Ghost")));
        assertThrows(ErrsException.Validation.class,
                () -> customers.addAddress(999_999_999L,
                        Map.of("line1", "1 Main St")));

        // F9: garbage customer-since date
        assertThrows(ErrsException.Validation.class,
                () -> customers.create(Map.of(
                        "customerKind", "business",
                        "companyName", "QA7 Date Co",
                        "customerSince", "not-a-date")));

        // F4-family: overlong fields at the column widths
        assertThrows(ErrsException.Validation.class,
                () -> customers.create(Map.of(
                        "customerKind", "business",
                        "companyName", "Z".repeat(201))));
        assertThrows(ErrsException.Validation.class,
                () -> customers.addContact(1L,
                        Map.of("name", "Z".repeat(201))));
        assertThrows(ErrsException.Validation.class,
                () -> customers.addAddress(1L,
                        Map.of("line1", "Z".repeat(201))));
        assertThrows(ErrsException.Validation.class,
                () -> customers.addAddress(1L,
                        Map.of("line1", "x", "country", "USA")));

        // exactly at the width is accepted
        long ok = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "Z".repeat(200)));
        plantedCustomers.add(ok);
        assertTrue(ok > 0);
    }

    @Test
    void vehicleLifecycleWithOwnershipLinks() {
        long cust = customers.create(Map.of(
                "customerKind", "person", "lastName", "Owner",
                "firstName", "Op"));
        plantedCustomers.add(cust);
        long veh = vehicles.create(Map.of(
                "kind", "vehicle", "vin", "TESTVIN" + System.nanoTime(),
                "make", "Testmake", "model", "Testmodel", "year", "2001"));
        plantedAssets.add(veh);
        vehicles.addLink(veh, cust, "owner", "2000-01-01", null);
        assertEquals(1, vehicles.byCustomer(cust, 0, 10).size());
        long linkId = (Long) vehicles.links(veh).get(0).get("id");
        vehicles.endLink(veh, linkId, "2024-12-31");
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
            net.errs.engine.EngineHolder holder = engineHolder();
            var balance = holder.engine().readTx(
                    c -> holder.engine().ar().customerBalance(c, id));
            assertTrue(balance != null);
        }
    }
}
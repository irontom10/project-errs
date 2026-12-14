package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.nav.NavRegistry;
import net.errs.internal.vendor.VendorService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Vendor module: master-data CRUD, validation, duplicate-code guard,
 * page rendering, nav registration and read access to a historical
 * (imported-style) vendor row. Balances are engine-owned reads.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineVendorsTest {

    @Autowired
    VendorService vendors;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    DataSource ds;
    @Autowired
    NavRegistry nav;

    private long newVendor(String suffix) throws Exception {
        return vendors.create(Map.of(
                "vendorCode", "VTEST-" + suffix,
                "name", "VENDOR TEST " + suffix,
                "phone", "555-0100",
                "active", "true"));
    }

    @Test
    void vendorCreateListUpdateLifecycle() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        long id = newVendor(suffix);
        assertTrue(id > 0);

        var rows = vendors.list("VTEST-" + suffix, 0, 25);
        assertEquals(1, rows.size());
        assertEquals("VENDOR TEST " + suffix, rows.get(0).name());
        assertEquals("555-0100", rows.get(0).phone());

        vendors.update(id, Map.of(
                "vendorCode", "VTEST-" + suffix,
                "name", "VENDOR TEST EDITED",
                "phone", "555-0200",
                "active", "true"));
        assertEquals("VENDOR TEST EDITED", vendors.get(id).name());

        // REST surface
        String created = mvc.perform(post("/api/v1/vendors")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorCode", "VAPI-" + suffix,
                        "name", "VENDOR API " + suffix))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertTrue(created.contains("vendorId"));

        mvc.perform(get("/api/v1/vendors?q=VAPI-" + suffix))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/vendors/" + id)
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorCode", "VTEST-" + suffix,
                        "name", "VENDOR TEST PUT",
                        "active", "true"))))
                .andExpect(status().isOk());
        assertEquals("VENDOR TEST PUT", vendors.get(id).name());

        mvc.perform(get("/api/v1/vendors/" + id + "/balance"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/vendors/" + id + "/bills"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/vendors/" + id + "/payments"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/vendors/" + id + "/parts"))
                .andExpect(status().isOk());
    }

    @Test
    void blankVendorNameRejected() throws Exception {
        assertThrows(ErrsException.Validation.class,
                () -> vendors.create(Map.of("vendorCode", "X1")));
        mvc.perform(post("/api/v1/vendors")
                .contentType("application/json")
                .content(mapper.writeValueAsString(
                        Map.of("vendorCode", "X2", "name", "  "))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicateVendorCodeRejected() throws Exception {
        String code = "VDUP-" + System.nanoTime();
        vendors.create(Map.of("vendorCode", code, "name", "First"));
        assertThrows(ErrsException.Duplicate.class,
                () -> vendors.create(Map.of("vendorCode", code,
                        "name", "Second")));
        mvc.perform(post("/api/v1/vendors")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorCode", code, "name", "Third"))))
                .andExpect(status().isConflict());
    }

    @Test
    void pagesRender() throws Exception {
        long id = newVendor(String.valueOf(System.nanoTime()));
        mvc.perform(get("/vendors")).andExpect(status().isOk());
        mvc.perform(get("/vendors/new")).andExpect(status().isOk());
        mvc.perform(get("/vendors/" + id)).andExpect(status().isOk());
        mvc.perform(get("/vendors/" + id + "/edit"))
                .andExpect(status().isOk());
        mvc.perform(get("/vendors?q=VTEST"))
                .andExpect(status().isOk());
    }

    @Test
    void navRegistersVendorsMenu() {
        var items = nav.itemsFor("Vendors");
        assertTrue(items.stream().anyMatch(i ->
                i.label().equals("Vendor Maintenance")
                && i.href().equals("/vendors")));
        assertTrue(items.stream().anyMatch(i ->
                i.href().equals("/purchasing")));
        // AP surfaces live under Accounting Detail in the legacy app
        // (kb/07 AP path), not under Vendors.
        var acct = nav.itemsFor("Accounting Detail");
        assertTrue(acct.stream().anyMatch(i ->
                i.label().equals("Accounts Payable")
                && i.href().equals("/ap")));
        assertTrue(acct.stream().anyMatch(i ->
                i.href().equals("/ap/payments")));
    }

    @Test
    void importedHistoricalVendorReadable() throws Exception {
        // seed a legacy-style imported row directly (read-only fixture,
        // exactly what tools/import_history.py would leave behind)
        String code = "HIST-" + System.nanoTime();
        long id;
        try (var c = ds.getConnection()) {
            id = TestEnv.insertReturnKey(c,
                    "INSERT INTO vendors (vendor_code, name, contact_name,"
                    + " phone, email, address_line1, city, region,"
                    + " postal_code, country_code, notes, active)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'US', ?, TRUE)",
                    code, "HISTORICAL IMPORTED VENDOR", "Old Contact",
                    "555-9999", "old@vendor.test", "1 Legacy Way",
                    "Springfield", "IL", "62701", "imported fixture");
        }
        var row = vendors.get(id);
        assertEquals("HISTORICAL IMPORTED VENDOR", row.name());
        assertEquals("555-9999", row.phone());
        assertEquals("1 Legacy Way", row.addressLine1());
        assertNotNull(row.balance(), "engine balance must be readable");

        assertTrue(vendors.list(code, 0, 25).stream()
                .anyMatch(r -> r.id() == id));
        mvc.perform(get("/api/v1/vendors/" + id))
                .andExpect(status().isOk());

        // engine-owned balance read for the historical vendor
        BigDecimal bal = vendors.balance(id);
        assertNotNull(bal);
        assertEquals(0, BigDecimal.ZERO.compareTo(bal),
                "fresh vendor balance must be zero, was " + bal);
    }
}
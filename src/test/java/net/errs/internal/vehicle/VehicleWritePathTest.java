package net.errs.internal.vehicle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** QA-8 write-path battery for the vehicles module: column-width caps
 *  (F4-family), link/transfer date parsing (F9-family), FK reference
 *  existence (F7-family) and asset-scoped link termination. Disposable
 *  fixtures (QA8PV tags), deleted in finally. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class VehicleWritePathTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    VehicleService vehicles;
    @Autowired
    DataSource ds;

    private long fixtureCustomer(String tag) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO customers (company_name) VALUES (?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "QA8PV " + tag);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long fixtureAsset(String unit, String vin) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO assets (asset_kind, unit_number, vin)"
                     + " VALUES ('vehicle', ?, ?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, unit);
            ps.setString(2, vin);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private int countAssets(String unitPrefix) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM assets WHERE unit_number LIKE ?")) {
            ps.setString(1, unitPrefix + "%");
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private void cleanup(List<Long> assets, List<Long> customers)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            for (long a : assets) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM asset_customer_links WHERE asset_id = ?")) {
                    ps.setLong(1, a);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM assets WHERE asset_id = ?")) {
                    ps.setLong(1, a);
                    ps.executeUpdate();
                }
            }
            for (long cu : customers) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM customers WHERE customer_id = ?")) {
                    ps.setLong(1, cu);
                    ps.executeUpdate();
                }
            }
            // safety net: QA8PV-tagged fixtures even if an id list was
            // missed mid-test (a rejected write must never leak rows)
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM asset_customer_links WHERE asset_id IN"
                    + " (SELECT asset_id FROM assets WHERE vin LIKE"
                    + " 'QA8PV-%')")) {
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM assets WHERE vin LIKE 'QA8PV-%'")) {
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM customers WHERE company_name LIKE"
                    + " 'QA8PV %'")) {
                ps.executeUpdate();
            }
        }
    }

    @Test
    void oversizedVehicleFieldsAreRejectedAtTheEdge() throws Exception {
        // F11 (F4-family): raw truncation errors used to surface as 500.
        assertThrows(ErrsException.Validation.class, () -> vehicles.create(
                Map.of("unitNumber", "Z".repeat(300),
                        "vin", "QA8PV-T1")));
        assertThrows(ErrsException.Validation.class, () -> vehicles.create(
                Map.of("vin", "V".repeat(60), "unitNumber", "QA8PV-T2")));
        assertThrows(ErrsException.Validation.class, () -> vehicles.create(
                Map.of("kind", "K".repeat(31), "vin", "QA8PV-T3")));
        assertThrows(ErrsException.Validation.class, () -> vehicles.update(
                1L, Map.of("unitNumber", "Z".repeat(300))));
        // exactly at the width is still accepted (QA-3 contract)
        long asset = vehicles.create(Map.of(
                "unitNumber", "U".repeat(100), "vin", "QA8PV-AT-WIDTH"));
        try {
            assertTrue(asset > 0);
            assertEquals(1, countAssets("U".repeat(100)));
        } finally {
            cleanup(List.of(asset), List.of());
        }
    }

    @Test
    void garbageLinkDatesAreRejectedAtTheEdge() throws Exception {
        // F12 (F9-family): Date.valueOf threw uncaught
        // IllegalArgumentException (500) on every raw link date.
        long customer = fixtureCustomer("date");
        long asset = fixtureAsset("QA8PV-DATE", "QA8PV-DVIN");
        try {
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.addLink(asset, customer, "owner",
                            "garbage", null));
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.addLink(asset, customer, "owner",
                            "2020-01-01", "nope"));
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.transfer(asset, customer, "garbage"));
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.endLink(asset, 999_999_999L, "garbage"));
            assertThrows(ErrsException.Validation.class, () -> {
                Map<String, String> f = new java.util.HashMap<>(
                        Map.of("unitNumber", "QA8PV-DATE2",
                                "customerId", String.valueOf(customer),
                                "linkFrom", "not-a-date"));
                vehicles.createWithOwner(f);
            });
            // no partial vehicle behind the rejected createWithOwner
            assertEquals(0, countAssets("QA8PV-DATE2"));
        } finally {
            cleanup(List.of(asset), List.of(customer));
        }
    }

    @Test
    void missingReferencesAreRejectedAtTheEdge() throws Exception {
        // F13 (F7-family): nonexistent asset/customer references were
        // raw FK violations (500).
        long customer = fixtureCustomer("fk");
        long asset = fixtureAsset("QA8PV-FK", "QA8PV-FKVIN");
        try {
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.addLink(999_999_999L, customer,
                            "owner", null, null));
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.addLink(asset, 999_999_999L, "owner",
                            null, null));
            // atomicity: a rejected transfer must not end the owner
            // link first (pre-fix the UPDATE ran before the FK failure)
            vehicles.addLink(asset, customer, "owner", "2020-01-01", null);
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.transfer(999_999_999L, customer,
                            "2020-06-01"));
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.transfer(asset, 999_999_999L,
                            "2020-06-01"));
            assertNull(vehicles.links(asset).get(0).get("until"));
        } finally {
            cleanup(List.of(asset), List.of(customer));
        }
    }

    @Test
    void endLinkIsScopedToTheAsset() throws Exception {
        // F14: an unknown link was a silent no-op (success), and a link
        // of another asset could be ended through this asset's URL.
        long customer = fixtureCustomer("scope");
        long assetA = fixtureAsset("QA8PV-SA", "QA8PV-SAVIN");
        long assetB = fixtureAsset("QA8PV-SB", "QA8PV-SBVIN");
        try {
            long linkB = vehicles.addLink(assetB, customer, "owner",
                    "2020-01-01", null);
            assertThrows(ErrsException.NotFound.class,
                    () -> vehicles.endLink(assetA, linkB, "2024-12-31"));
            assertThrows(ErrsException.NotFound.class,
                    () -> vehicles.endLink(assetA, 999_999_999L,
                            "2024-12-31"));
            // the foreign link is untouched
            assertNull(vehicles.links(assetB).get(0).get("until"));
            vehicles.endLink(assetB, linkB, "2024-12-31");
            assertEquals("2024-12-31", vehicles.links(assetB).get(0).get("until"));
        } finally {
            cleanup(List.of(assetA, assetB), List.of(customer));
        }
    }

    @Test
    void datesCannotViolateTheLinkPeriodCheck() throws Exception {
        // F16: ck_asset_link_period (valid_until >= valid_from) — an end
        // date or transfer date before the link start was a raw CHECK
        // violation (500), confirmed live on dev before the fix.
        long customer = fixtureCustomer("check");
        long asset = fixtureAsset("QA8PV-CHK", "QA8PV-CHKVIN");
        try {
            long link = vehicles.addLink(asset, customer, "owner",
                    "2024-01-01", null);
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.endLink(asset, link, "2020-01-01"));
            assertThrows(ErrsException.Validation.class,
                    () -> vehicles.transfer(asset, customer, "2020-06-01"));
            // both rejected operations leave the link untouched
            assertNull(vehicles.links(asset).get(0).get("until"));
            // a valid end date still works
            vehicles.endLink(asset, link, "2024-06-01");
            assertEquals("2024-06-01",
                    vehicles.links(asset).get(0).get("until"));
        } finally {
            cleanup(List.of(asset), List.of(customer));
        }
    }

    @Test
    void validWritePathsStillWork() throws Exception {
        // happy path + legacy transfer parity (kb/15-parity-matrix:
        // transfer ends valid links + opens owner link)
        long owner = fixtureCustomer("owner");
        long newOwner = fixtureCustomer("newowner");
        long asset = vehicles.createWithOwner(Map.of(
                "unitNumber", "QA8PV-HAPPY", "vin", "QA8PV-HVIN",
                "make", "QA8PV Make", "model", "QA8PV Model",
                "year", "2001", "customerId", String.valueOf(owner),
                "linkFrom", "2020-01-01"));
        try {
            assertNotNull(vehicles.get(asset));
            assertEquals(1, vehicles.byCustomer(owner, 0, 10).size());
            vehicles.transfer(asset, newOwner, "2024-06-01");
            var links = vehicles.links(asset);
            assertEquals(2, links.size());
            int open = 0;
            int ended = 0;
            for (var l : links) {
                if (l.get("until") == null) {
                    open++;
                    assertEquals("QA8PV newowner", l.get("who"));
                } else {
                    ended++;
                    assertEquals("2024-06-01", l.get("until"));
                    assertEquals("QA8PV owner", l.get("who"));
                }
            }
            assertEquals(1, open, "exactly one open owner link");
            assertEquals(1, ended, "the prior link ends at the transfer date");
        } finally {
            cleanup(List.of(asset), List.of(owner, newOwner));
        }
    }

    @Test
    void pageEndpointsEnforceTheEdge() throws Exception {
        // controller wiring: a garbage link date is a 400 — asset 1 and
        // customer 1 exist in the dev DB, so the date is the only bad
        // input (and the rejected write must leave no link behind)
        mvc.perform(post("/vehicles/1/links")
                        .param("customerId", "1")
                        .param("kind", "owner")
                        .param("from", "garbage"))
                .andExpect(status().isBadRequest());
        // unknown vehicle -> 404 before any write
        mvc.perform(post("/vehicles/999999999")
                        .param("unitNumber", "QA8PV-404"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/vehicles"))
                .andExpect(status().isOk());
    }

    @Test
    void pageEndpointsWireTransferAndEndThroughHttp() throws Exception {
        // fx-probe-vehicles: the form-encoded page wiring for the
        // transfer/end surfaces (the service-level twins above prove
        // the edge classes; these prove the controller paths).
        long owner = fixtureCustomer("wire-owner");
        long newOwner = fixtureCustomer("wire-new");
        long asset = fixtureAsset("QA8PV-WIRE", "QA8PV-WIREVIN");
        try {
            long operatorLink = vehicles.addLink(asset, newOwner,
                    "operator", "2026-02-01", null);
            mvc.perform(post("/vehicles/" + asset + "/links/" + operatorLink
                            + "/end").param("until", "2026-06-01"))
                    .andExpect(status().isFound());
            assertEquals("2026-06-01",
                    vehicles.links(asset).get(0).get("until"));
            // foreign link through this asset's URL -> 404
            mvc.perform(post("/vehicles/" + asset + "/links/999999999/end")
                            .param("until", "2026-07-01"))
                    .andExpect(status().isNotFound());
            // legacy frmVehicleTransfer parity through the page route
            mvc.perform(post("/vehicles/" + asset + "/transfer")
                            .param("customerId", String.valueOf(owner))
                            .param("from", "2026-09-01"))
                    .andExpect(status().isFound());
            var links = vehicles.links(asset);
            assertEquals(2, links.size());
            int open = 0;
            for (var l : links) {
                if (l.get("until") == null) {
                    open++;
                    assertEquals("QA8PV wire-owner", l.get("who"));
                }
            }
            assertEquals(1, open, "the transfer opens exactly one owner link");
            // rejected transfer leaves the open link untouched
            mvc.perform(post("/vehicles/" + asset + "/transfer")
                            .param("customerId", "999999999")
                            .param("from", "2026-10-01"))
                    .andExpect(status().isBadRequest());
            open = 0;
            for (var l : vehicles.links(asset)) {
                if (l.get("until") == null) {
                    open++;
                }
            }
            assertEquals(1, open, "a rejected transfer ends nothing");
        } finally {
            cleanup(List.of(asset), List.of(owner, newOwner));
        }
    }

    @Test
    void apiSurfaceRoundTripsJson() throws Exception {
        // fx-probe-vehicles: the /api/v1/vehicles JSON family (CONVENTIONS
        // §4) — create/get/history/link/end/update plus the edge classes;
        // form-encoded reads as 415 (harness artifact, documented).
        long customer = fixtureCustomer("api");
        String unit = "QA8PV-API";
        String created = mvc.perform(post("/api/v1/vehicles")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"unitNumber\":\"" + unit
                                + "\",\"vin\":\"QA8PV-APIVIN\"}"))
                .andExpect(status().isCreated()).andReturn()
                .getResponse().getContentAsString();
        long asset = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).get("vehicleId").asLong();
        try {
            assertTrue(asset > 0);
            String one = mvc.perform(get("/api/v1/vehicles/" + asset))
                    .andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertTrue(one.contains("\"id\":" + asset));
            mvc.perform(get("/api/v1/vehicles/" + asset + "/history"))
                    .andExpect(status().isOk());
            String linked = mvc.perform(post("/api/v1/vehicles/" + asset
                            + "/links").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"customerId\":" + customer
                            + ",\"kind\":\"owner\",\"from\":\"2026-01-01\"}"))
                    .andExpect(status().isCreated()).andReturn()
                    .getResponse().getContentAsString();
            long linkId = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(linked).get("linkId").asLong();
            mvc.perform(post("/api/v1/vehicles/" + asset + "/links/" + linkId
                            + "/end").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"until\":\"2026-12-31\"}"))
                    .andExpect(status().isOk());
            assertEquals("2026-12-31",
                    vehicles.links(asset).get(0).get("until"));
            mvc.perform(put("/api/v1/vehicles/" + asset)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"unitNumber\":\"" + unit
                                    + "\",\"year\":\"2003\"}"))
                    .andExpect(status().isOk());
            assertEquals("2003", vehicles.get(asset).year());
            // edge classes
            mvc.perform(post("/api/v1/vehicles")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"make\":\"NoIdentifiers\"}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(put("/api/v1/vehicles/" + asset)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"year\":\"abc\"}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(get("/api/v1/vehicles/999999999"))
                    .andExpect(status().isNotFound());
            // content-type artifact: the API family takes JSON only
            mvc.perform(post("/api/v1/vehicles/" + asset + "/links/" + linkId
                            + "/end")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .content("until=2027-01-01"))
                    .andExpect(status().isUnsupportedMediaType());
        } finally {
            cleanup(List.of(asset), List.of(customer));
        }
    }
}

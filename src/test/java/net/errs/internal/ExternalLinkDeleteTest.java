package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import net.errs.internal.vehicle.VehicleCatalogService;
import net.errs.internal.zipcode.ZipCodeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Hard deletes remove the row's external_record_links trace in the
 *  same transaction (MariaDB side of the equivalence the H2 portable
 *  store covers in ExperimentModeModulesTest): the link delete is a
 *  single-table delete scoped by entity_type + local_id, so links of
 *  other entity types sharing the local id survive. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ExternalLinkDeleteTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ZipCodeService zips;
    @Autowired
    VehicleCatalogService catalogs;
    @Autowired
    DataSource ds;

    private void link(String entityType, long localId, String externalId)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            Long systemId;
            try (var ps = c.prepareStatement(
                    "SELECT external_system_id FROM external_systems"
                    + " WHERE system_code='hist-deltest'");
                 var rs = ps.executeQuery()) {
                systemId = rs.next() ? rs.getLong(1) : null;
            }
            if (systemId == null) {
                try (var ps = c.prepareStatement(
                        "INSERT INTO external_systems (system_code,"
                        + " display_name, system_kind)"
                        + " VALUES ('hist-deltest','HIST deltest','legacy')")) {
                    ps.executeUpdate();
                }
                try (var ps = c.prepareStatement(
                        "SELECT external_system_id FROM external_systems"
                        + " WHERE system_code='hist-deltest'");
                     var rs = ps.executeQuery()) {
                    rs.next();
                    systemId = rs.getLong(1);
                }
            }
            try (var ps = c.prepareStatement(
                    "INSERT INTO external_record_links (external_system_id,"
                    + " entity_type, local_id, external_table, external_id)"
                    + " VALUES (?, ?, ?, 'tblX', ?)")) {
                ps.setLong(1, systemId);
                ps.setString(2, entityType);
                ps.setLong(3, localId);
                ps.setString(4, externalId);
                ps.executeUpdate();
            }
        }
    }

    private int linkCount(String entityType, long localId)
            throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM external_record_links"
                     + " WHERE entity_type = ? AND local_id = ?")) {
            ps.setString(1, entityType);
            ps.setLong(2, localId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    @Test
    void zipDeleteRemovesItsLinkAndKeepsOtherEntityLinks()
            throws Exception {
        String zip = "ELZ" + System.nanoTime() % 1000000000L;
        long zipId = zips.create(zip, "Linkville", "TX", "Link County");
        link("zip_code", zipId, "z1");
        link("unrelated_kind", zipId, "u1");
        zips.delete(zipId);
        assertThrows(ErrsException.NotFound.class, () -> zips.lookup(zip));
        assertEquals(0, linkCount("zip_code", zipId));
        assertEquals(1, linkCount("unrelated_kind", zipId));
    }

    @Test
    void makeDeleteRemovesItsLinkRow() throws Exception {
        long makeId = catalogs.addMake("ELM" + System.nanoTime() % 1000000000L);
        link("vehicle_make", makeId, "m1");
        catalogs.deleteMake(makeId);
        assertEquals(0, linkCount("vehicle_make", makeId));
    }
}

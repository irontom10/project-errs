package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.Map;
import net.errs.engine.ErrsException;
import net.errs.internal.vendor.VendorService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** FX-sweep-parts F4: the alias and vendor-part reference writes of
 *  PartService bound uncapped text into fixed-width columns
 *  (part_aliases.alternate_number VARCHAR(120), part_aliases.alias_kind
 *  VARCHAR(20), vendor_parts.vendor_part_number VARCHAR(120) — widths
 *  identical in errs_db_2 and portable-v1.sql). Over-width input fell
 *  through to MariaDB 1406 / H2 conversion errors as Invariant 500;
 *  the edge now caps with the house message and exactly-at-width stays
 *  accepted (QA-3 contract). */
@SpringBootTest
@ActiveProfiles("dev")
class PartRefWidthTest {

    private static final long MISSING = 999999999L;

    @Autowired
    PartService parts;
    @Autowired
    VendorService vendors;
    @Autowired
    javax.sql.DataSource dataSource;

    private static String s(int n, char c) {
        return String.valueOf(c).repeat(n);
    }

    @Test
    void aliasAndVendorPartWidthsCappedAtEdge() throws Exception {
        String run = String.valueOf(System.nanoTime());
        String number = "FXA-" + run;
        long part = parts.create(new PartService.PartRequest(
                number, "ref width fixture", null, true,
                BigDecimal.ZERO, BigDecimal.ZERO, Map.of()));
        long vendor = vendors.create(Map.of(
                "vendorCode", "FXA-V" + run,
                "name", "FX vendor ref fixture",
                "active", "true"));
        try {
            // Over-width: Validation 400 (was Invariant 500).
            assertEquals("alternate number too long (max 120 characters)",
                    assertThrows(ErrsException.Validation.class,
                            () -> parts.addAlias(part, s(121, 'A'), null))
                    .getMessage());
            assertEquals("alias kind too long (max 20 characters)",
                    assertThrows(ErrsException.Validation.class,
                            () -> parts.addAlias(part, "ok-" + run, s(21, 'K')))
                    .getMessage());
            assertEquals("vendor part number too long (max 120 characters)",
                    assertThrows(ErrsException.Validation.class,
                            () -> parts.addVendorPart(part, vendor,
                                    s(121, 'V'), BigDecimal.ZERO))
                    .getMessage());
            // Baselines: exactly-at-width accepted; refs still validated.
            assertThrows(ErrsException.Validation.class,
                    () -> parts.addAlias(MISSING, "x", null));
            long alias = parts.addAlias(part, s(120, 'B'), s(20, 'K'));
            org.junit.jupiter.api.Assertions.assertTrue(alias > 0);
            long vp = parts.addVendorPart(part, vendor, s(120, 'W'),
                    BigDecimal.ZERO);
            org.junit.jupiter.api.Assertions.assertTrue(vp > 0);
        } finally {
            clean(run);
        }
    }

    private void clean(String run) throws Exception {
        String like = "FXA-" + run + "%";
        try (Connection c = dataSource.getConnection()) {
            exec(c, "DELETE FROM part_aliases WHERE part_id IN"
                    + " (SELECT part_id FROM parts WHERE part_number LIKE ?)",
                    like);
            exec(c, "DELETE FROM vendor_parts WHERE part_id IN"
                    + " (SELECT part_id FROM parts WHERE part_number LIKE ?)",
                    like);
            exec(c, "DELETE FROM vendor_parts WHERE vendor_id IN"
                    + " (SELECT vendor_id FROM vendors WHERE vendor_code LIKE ?)",
                    like);
            exec(c, "DELETE FROM parts WHERE part_number LIKE ?", like);
            exec(c, "DELETE FROM vendors WHERE vendor_code LIKE ?", like);
        }
    }

    private static void exec(Connection c, String sql, Object arg)
            throws Exception {
        try (var ps = c.prepareStatement(sql)) {
            ps.setString(1, (String) arg);
            ps.executeUpdate();
        }
    }
}

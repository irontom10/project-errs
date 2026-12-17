package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.sql.Connection;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** FX-sweep-parts F4: PartGroupService.save bound the group description
 *  raw into part_groups.description VARCHAR(50) (widths identical in
 *  errs_db_2 and portable-v1.sql) and the numeric bands/prices past
 *  their column widths (percent/b/c/d DECIMAL(9,4), min/max
 *  DECIMAL(19,4)). Over-width input was MariaDB 1406/1264 / H2
 *  conversion -> Invariant 500; the edge now caps text with the house
 *  message and bounds the numeric columns, exactly-at-width stays
 *  accepted (QA-3 contract). The group id cap moves onto the same
 *  house message. */
@SpringBootTest
@ActiveProfiles("dev")
class PartGroupWidthTest {

    @Autowired
    PartGroupService groups;
    @Autowired
    javax.sql.DataSource dataSource;

    private static String s(int n, char c) {
        return String.valueOf(c).repeat(n);
    }

    private static BigDecimal[] zeroBands() {
        BigDecimal[] b = new BigDecimal[15];
        java.util.Arrays.fill(b, BigDecimal.ZERO);
        return b;
    }

    private static final BigDecimal PCT_MAX = new BigDecimal("99999.9999");
    private static final BigDecimal RANGE_MAX =
            new BigDecimal("999999999999999.9999");

    @Test
    void overwidthInputsRejectedAtTheEdge() {
        String run = String.valueOf(System.nanoTime());
        String id = ("FXG-" + run + s(60, 'g')).substring(0, 51);
        try {
            // group id: house message (was "must be 50 characters or fewer")
            assertEquals("group id too long (max 50 characters)",
                    assertThrows(ErrsException.Validation.class,
                            () -> groups.save(id, "desc", false, false,
                                    zeroBands(), BigDecimal.ZERO,
                                    BigDecimal.ZERO, BigDecimal.ZERO))
                    .getMessage());
            // description VARCHAR(50): was Invariant 500.
            assertEquals("group description too long (max 50 characters)",
                    assertThrows(ErrsException.Validation.class,
                            () -> groups.save("FXG-" + run, s(51, 'D'),
                                    false, false, zeroBands(),
                                    BigDecimal.ZERO, BigDecimal.ZERO,
                                    BigDecimal.ZERO))
                    .getMessage());
            // percent band DECIMAL(9,4): was 1264 -> Invariant 500.
            BigDecimal[] pct = zeroBands();
            pct[2] = new BigDecimal("99999999999");
            assertEquals("percent1 too large (max 99999.9999)",
                    assertThrows(ErrsException.Validation.class,
                            () -> groups.save("FXG-" + run, "desc", false,
                                    false, pct, BigDecimal.ZERO,
                                    BigDecimal.ZERO, BigDecimal.ZERO))
                    .getMessage());
            // min band DECIMAL(19,4).
            BigDecimal[] min = zeroBands();
            min[0] = new BigDecimal("10000000000000000");
            assertEquals("min1 too large (max 999999999999999.9999)",
                    assertThrows(ErrsException.Validation.class,
                            () -> groups.save("FXG-" + run, "desc", false,
                                    false, min, BigDecimal.ZERO,
                                    BigDecimal.ZERO, BigDecimal.ZERO))
                    .getMessage());
            // ABCD price columns DECIMAL(9,4), both signs.
            assertEquals("b price too large (max 99999.9999)",
                    assertThrows(ErrsException.Validation.class,
                            () -> groups.save("FXG-" + run, "desc", false,
                                    false, zeroBands(),
                                    new BigDecimal("1000000"),
                                    BigDecimal.ZERO, BigDecimal.ZERO))
                    .getMessage());
            assertEquals("c price too large (max 99999.9999)",
                    assertThrows(ErrsException.Validation.class,
                            () -> groups.save("FXG-" + run, "desc", false,
                                    false, zeroBands(), BigDecimal.ZERO,
                                    new BigDecimal("-1000000"),
                                    BigDecimal.ZERO))
                    .getMessage());
        } finally {
            clean(run);
        }
    }

    @Test
    void exactlyAtWidthAccepted() {
        String run = String.valueOf(System.nanoTime());
        String id = ("FXG-" + run + s(60, 'g')).substring(0, 50);
        BigDecimal[] bands = zeroBands();
        bands[0] = RANGE_MAX;
        bands[1] = RANGE_MAX;
        bands[2] = PCT_MAX;
        try {
            assertDoesNotThrow(() -> groups.save(id, s(50, 'D'), true,
                    true, bands, PCT_MAX, PCT_MAX, PCT_MAX));
            assertNotNull(groups.get(id));
            // Upsert path keeps the edge (second save at width).
            assertDoesNotThrow(() -> groups.save(id, s(50, 'E'), true,
                    true, bands, PCT_MAX, PCT_MAX, PCT_MAX));
        } finally {
            clean(run);
        }
    }

    private void clean(String run) {
        try (Connection c = dataSource.getConnection();
             var ps = c.prepareStatement(
                     "DELETE FROM part_groups WHERE group_id LIKE ?")) {
            ps.setString(1, "FXG-" + run + "%");
            ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

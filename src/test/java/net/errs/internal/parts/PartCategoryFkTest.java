package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.Map;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** FIXES-FK HANDOFF fix: parts.category_id carried raw into
 *  fk_parts_category (Invariant 500 via duplicateOrInvariant).
 *  create/update now validate the category reference at the edge
 *  (Validation 400); the width contract (part_number 100,
 *  description 500) and the happy path keep their baselines. */
@SpringBootTest
@ActiveProfiles("dev")
class PartCategoryFkTest {

    private static final long MISSING = 999999999L;

    @Autowired
    PartService parts;

    @Test
    void bogusCategoryRejectedAndWidthsCapped() throws Exception {
        String run = String.valueOf(System.nanoTime());
        String number = "CFK-" + run;
        try {
            assertThrows(ErrsException.Validation.class,
                    () -> parts.create(new PartService.PartRequest(
                            number, "desc", MISSING, true,
                            BigDecimal.ZERO, BigDecimal.ZERO, Map.of())));
            assertThrows(ErrsException.Validation.class,
                    () -> parts.create(new PartService.PartRequest(
                            "X".repeat(101), "desc", null, true,
                            BigDecimal.ZERO, BigDecimal.ZERO, Map.of())));
            assertThrows(ErrsException.Validation.class,
                    () -> parts.create(new PartService.PartRequest(
                            number + "W", "D".repeat(501), null, true,
                            BigDecimal.ZERO, BigDecimal.ZERO, Map.of())));
            long id = parts.create(new PartService.PartRequest(
                    number, "desc", null, true,
                    BigDecimal.ZERO, BigDecimal.ZERO, Map.of()));
            assertThrows(ErrsException.Validation.class,
                    () -> parts.update(id, new PartService.PartRequest(
                            number, "desc", MISSING, true,
                            BigDecimal.ZERO, BigDecimal.ZERO, Map.of())));
            // Happy path: a real category id round-trips.
            long category = parts.addCategory("CFK" + run, "FK fixture cat");
            assertDoesNotThrow(() -> parts.update(id,
                    new PartService.PartRequest(number, "desc", category,
                            true, BigDecimal.ZERO, BigDecimal.ZERO,
                            Map.of())));
            assertThrows(ErrsException.Duplicate.class,
                    () -> parts.create(new PartService.PartRequest(
                            number, "other", null, true,
                            BigDecimal.ZERO, BigDecimal.ZERO, Map.of())));
        } finally {
            try (var c = ds().getConnection();
                 var ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_number LIKE ?")) {
                ps.setString(1, "CFK-" + run + "%");
                ps.executeUpdate();
            }
            try (var c = ds().getConnection();
                 var ps = c.prepareStatement(
                         "DELETE FROM part_categories"
                         + " WHERE category_id = ?")) {
                ps.setLong(1, categoryOf(run));
                ps.executeUpdate();
            }
        }
    }

    /** The fixture category id, resolved by code (unique key). */
    private long categoryOf(String run) throws Exception {
        try (var c = ds().getConnection();
             var ps = c.prepareStatement(
                     "SELECT category_id FROM part_categories"
                     + " WHERE category_code = ?")) {
            ps.setString(1, "CFK" + run);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Autowired
    javax.sql.DataSource dataSource;

    private javax.sql.DataSource ds() {
        return dataSource;
    }
}

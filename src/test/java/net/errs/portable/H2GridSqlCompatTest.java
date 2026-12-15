package net.errs.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.errs.common.web.ListGrid;
import net.errs.internal.accounting.AccountingService;
import org.junit.jupiter.api.Test;

/** QA-OFFICE F2/F3 (2026-15): portable is the DEFAULT profile and runs
 *  on H2 MODE=MySQL. MySQL-isms in shared grid SQL 500 every fresh
 *  install: DATE_ADD(?, INTERVAL 1 DAY) kills every date-Max filter
 *  (F2), DATEDIFF(d1, d2) kills the whole AR aging page (F3). These
 *  tests execute the real production SQL fragments against the same
 *  H2 dialect options PortableStore uses. */
class H2GridSqlCompatTest {

    /** Mirrors PortableStore.OPTIONS — the exact portable H2 dialect. */
    private static final String OPTIONS = ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"
            + ";NON_KEYWORDS=VALUE,YEAR,MONTH,DAY,KEY,USER,POSITION,RANK";

    private java.sql.Connection h2() throws Exception {
        return DriverManager.getConnection(
                "jdbc:h2:mem:compat_" + UUID.randomUUID() + OPTIONS);
    }

    /** F2: the shared grid's date-Max filter must execute on H2 and
     *  keep the inclusive ending-day semantics. */
    @Test
    void dateMaxFilterExecutesOnH2WithEndingDayInclusive() throws Exception {
        var columns = List.of(
                new ListGrid.Column("due", "Due", "date", "r.due_on"));
        var filter = ListGrid.filters(
                Map.of("f_dueMax", "2026-12-31"), columns);
        assertFalse(filter.sql().contains("DATE_ADD"),
                "DATE_ADD(?, INTERVAL 1 DAY) is a MySQL-ism H2 2.x does not absorb");
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE r (due_on DATE)");
            c.createStatement().execute(
                    "INSERT INTO r VALUES (DATE '2026-12-31')");
            c.createStatement().execute(
                    "INSERT INTO r VALUES (DATE '2027-01-01')");
            try (var ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM r WHERE 1=1" + filter.sql())) {
                var args = filter.args();
                for (int i = 0; i < args.size(); i++)
                    ps.setObject(i + 1, args.get(i));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals(1L, rs.getLong(1),
                            "ending day inclusive on H2");
                }
            }
        }
    }

    /** F3: the aging bucket expression must execute on H2; the
     *  two-argument DATEDIFF(d1, d2) form is unsupported there and
     *  took the whole page down. Boundaries mirror bucket(long):
     *  30/60/90, NULL issued date ages as zero days. */
    @Test
    void agingBucketExecutesOnH2() throws Exception {
        String bucket = AccountingService.agingColumns().stream()
                .filter(c -> c.key().equals("bucket"))
                .findFirst().orElseThrow().sql();
        try (var c = h2()) {
            c.createStatement().execute(
                    "CREATE TABLE i (issued_on DATE)");
            c.createStatement().execute(
                    "INSERT INTO i VALUES (CURRENT_DATE), (NULL)");
            try (var ps = c.prepareStatement(
                    "SELECT " + bucket + " FROM i")) {
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    assertEquals("0-30", rs.getString(1),
                            "issued today ages as 0-30");
                    rs.next();
                    assertEquals("0-30", rs.getString(1),
                            "NULL issued date ages as zero days");
                }
            }
        }
    }
}
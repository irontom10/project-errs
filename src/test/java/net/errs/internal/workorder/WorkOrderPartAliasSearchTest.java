package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** Round-8 handoff (PARITY-PARTS HANDOFF): the WO-side part picker
 *  (WorkOrderViewService.partSearch) matched only part_number /
 *  description although part_aliases is the legacy tblPartsAlt
 *  symmetric cross-reference. The query now resolves any known number
 *  (part number, description, or ANY alias kind — the kb/06
 *  resolve-ANY-known-number rule), exact hits rank ahead of
 *  prefix/contains hits (the proven PartService.list pattern), a part
 *  appears exactly once even when several of its aliases match, and
 *  the result set stays capped by the caller's limit.
 *  Fixture-tagged (WPA-<run>) and self-cleaning; dev-profile MySQL.
 *  The portable H2 dialect is covered by WorkOrderPartSearchCompatTest. */
@SpringBootTest
@ActiveProfiles("dev")
class WorkOrderPartAliasSearchTest {

    @Autowired
    WorkOrderViewService view;
    @Autowired
    DataSource ds;

    private long part(String number) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, "WPA fixture part " + number);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long partWith(String number, String description)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, description);
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void alias(long partId, String number, String kind)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO part_aliases (part_id, alternate_number,"
                     + " alias_kind) VALUES (?, ?, ?)")) {
            ps.setLong(1, partId);
            ps.setString(2, number);
            ps.setString(3, kind);
            ps.executeUpdate();
        }
    }

    private List<Map<String, Object>> search(String q, int limit) {
        return view.partSearch(q, limit);
    }

    private static List<Long> ids(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> ((Number) r.get("id")).longValue())
                .toList();
    }

    @Test
    void pickerResolvesAnyKnownNumberWithExactPrecedenceAndCap()
            throws Exception {
        String run = String.valueOf(System.nanoTime());
        String pfx = "WPA-" + run + "-";
        long host = part(pfx + "HOST");
        long decoy = part(pfx + "XYZ");
        long mid = part(pfx + "MID");
        try {
            // The host part carries several matching aliases.
            alias(host, pfx + "X", "alternate");
            alias(host, pfx + "SKU", "sku");

            // Exact alias hit resolves the part (the round-8 gap: the
            // picker found parts only by their own number/description).
            List<Map<String, Object>> viaAlias = search(pfx + "X", 20);
            assertTrue(ids(viaAlias).contains(host),
                    "alias alternate_number must match");
            // EXISTS keeps exactly one row per part when several
            // aliases of the same part match.
            assertEquals(1, ids(viaAlias).stream().filter(id -> id == host)
                    .count(), "one row per part");
            // Exact alias hit ranks ahead of the prefix decoy
            // (WPA-<run>-XYZ prefix-matches the query's number part).
            assertEquals(host, ids(viaAlias).get(0),
                    "exact alias hit ranks first");

            // Any alias kind resolves (sku included).
            assertTrue(ids(search(pfx + "SKU", 20)).contains(host),
                    "alias of sku kind must match");

            // The part's own number still matches.
            assertTrue(ids(search(pfx + "HOST", 20)).contains(host),
                    "own part number must still match");

            // Substring on the part number is preserved (previous
            // LIKE %q% behaviour): MID is mid-number, not a prefix.
            assertTrue(ids(search("MID", 20)).contains(mid),
                    "part number substring must still match");

            // Capped results: four prefix parts, limit 2 -> 2 rows.
            for (int i = 1; i <= 4; i++) {
                part(pfx + "C" + i);
            }
            assertEquals(2, search(pfx + "C", 2).size(),
                    "result set must respect the cap");
            assertEquals(4, search(pfx + "C", 500).size(),
                    "cap above the fixture set returns all matches");

            // Empty query keeps the baseline behaviour (capped list).
            assertEquals(3, search("", 3).size(),
                    "empty query returns a capped baseline list");

            // Unknown query returns no rows.
            assertTrue(search(pfx + "NOPE", 50).isEmpty(),
                    "unknown query returns nothing");
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM part_aliases WHERE part_id IN"
                         + " (SELECT part_id FROM parts WHERE"
                         + " part_number LIKE ?)")) {
                ps.setString(1, pfx + "%");
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_number LIKE ?")) {
                ps.setString(1, pfx + "%");
                ps.executeUpdate();
            }
        }
    }

    @Test
    void numberSubstringOutranksDescriptionOnlyHit() throws Exception {
        // Jesse, Dec 17: a part number query must never rank a
        // description-only hit above a number hit. Before the
        // contains-tier split both tiers shared rank 2 and the
        // alphabetical part_number tie breaker put the description
        // part on top ("searching via the description instead of
        // our part number"). Fixture-tagged (query contains the
        // nanoTime run) and self-cleaning.
        String run = String.valueOf(System.nanoTime());
        String q = "WPQ" + run;
        long numPart = partWith("ZN" + q, "plain fixture number");
        long descPart = partWith("ZD-PART-" + run, q + " widget fixture");
        try {
            List<Long> order = ids(search(q, 50));
            assertTrue(order.contains(numPart)
                            && order.contains(descPart),
                    "both the number and the description hit match");
            assertTrue(order.indexOf(numPart) < order.indexOf(descPart),
                    "part number substring hit must outrank the"
                    + " description-only hit");
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_number LIKE ?"
                         + " OR description LIKE ?")) {
                ps.setString(1, "%" + q + "%");
                ps.setString(2, "%" + q + "%");
                ps.executeUpdate();
            }
        }
    }
}

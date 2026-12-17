package net.errs.internal.parts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.parts.PartService.Page;
import net.errs.internal.parts.PartService.PartRow;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** FIXES-WONEW SUSPECTED fix: the catalog list (?q=) searched only
 *  part_number/description although part_aliases is the legacy
 *  tblPartsAlt symmetric cross-reference. A query now matches any
 *  known number of a part (its own number, its SKU or any alias —
 *  kb/06 resolve-ANY-known-number rule), exact hits rank ahead of
 *  prefix/contains hits, and a part appears exactly once even when
 *  several of its aliases match. Fixture-tagged and self-cleaning. */
@SpringBootTest
@ActiveProfiles("dev")
class PartAliasSearchTest {

    @Autowired
    PartService parts;
    @Autowired
    DataSource ds;

    private long part(String number) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, "alias fixture part " + number);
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

    @Test
    void queryResolvesAnyKnownNumberWithExactPrecedence() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long host = part("ALS-" + run + "-HOST");
        long decoy = part("ALS-" + run + "-XYZ");
        try {
            // The host part carries several matching aliases.
            alias(host, "ALS-" + run + "-X", "alternate");
            alias(host, "ALS-" + run + "-Y", "alternate");
            alias(host, "ALS-" + run + "-SKU", "sku");
            // The decoy only prefix-matches the query through its own
            // part number: it must rank below the exact alias hit.

            // Any known number resolves the owning part, including
            // via the SKU kind (symmetric tblPartsAlt semantics).
            List<Long> viaAlias = parts.list("ALS-" + run + "-Y", 1, 50)
                    .items().stream().map(PartRow::partId).toList();
            assertTrue(viaAlias.contains(host),
                    "alias alternate_number must match");
            List<Long> viaSku = parts.list("ALS-" + run + "-SKU", 1, 50)
                    .items().stream().map(PartRow::partId).toList();
            assertTrue(viaSku.contains(host),
                    "alias of sku kind must match");

            // EXISTS keeps exactly one row per part for the exact hit.
            Page<PartRow> hits = parts.list("ALS-" + run + "-X", 1, 50);
            long hostRows = hits.items().stream()
                    .filter(r -> r.partId() == host).count();
            assertEquals(1, hostRows,
                    "EXISTS predicate keeps one row per part");
            // Exact alias hit ranks ahead of the prefix/contains decoy.
            assertEquals(host, hits.items().get(0).partId(),
                    "exact alias hit ranks first");

            // The part's own number still matches a part that merely
            // references it as an alias (direction: querying the host
            // number returns the host, and the SKU alias surfaces too).
            assertFalse(parts.list("ALS-" + run + "-HOST", 1, 50).items()
                    .stream().noneMatch(r -> r.partId() == host));

            // Empty query still lists everything (baseline preserved).
            assertTrue(parts.list("", 1, 5).total() > 0);
            // Unknown query returns no rows.
            assertEquals(0,
                    parts.list("ALS-" + run + "-NOPE", 1, 50).total());
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM part_aliases WHERE part_id IN"
                         + " (SELECT part_id FROM parts WHERE"
                         + " part_number LIKE ?)")) {
                ps.setString(1, "ALS-" + run + "%");
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM parts WHERE part_number LIKE ?")) {
                ps.setString(1, "ALS-" + run + "%");
                ps.executeUpdate();
            }
        }
    }

    @Test
    void catalogContainsTierOutranksDescriptionOnlyHit() throws Exception {
        // Same precedence rule as the WO picker
        // (WorkOrderViewService.partSearchRank): on the Part Search
        // page the rank gates which rows survive the LIMIT — a part
        // number substring hit must take the page slot ahead of a
        // description-only hit. Before the contains-tier split both
        // shared rank 2 and the part_number tie breaker let the
        // description part win the slot.
        String run = String.valueOf(System.nanoTime());
        String q = "ALSQ" + run;
        long numPart = partWith("ZN" + q, "plain fixture number");
        long descPart = partWith("ZD-PART-" + run, q + " widget fixture");
        try {
            var page = parts.searchPage(java.util.Map.of("q", q),
                    false, 1, 1);
            assertEquals(2, page.total(),
                    "both fixtures match the query");
            assertEquals(1, page.items().size(), "cap honored");
            assertEquals(numPart, page.items().get(0).partId(),
                    "part number substring hit must outrank the"
                    + " description-only hit under the cap");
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

package net.errs.internal.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Registry integrity guard for the report subsystem (kb/12 + kb/16):
 *
 * <ul>
 *   <li>exactly 107 report family beans are registered;</li>
 *   <li>no two families share a reportId (the route map would
 *       silently drop one);</li>
 *   <li>the union of every family's legacyReportNames() covers all
 *       263 legacy report names from the Autos2000 MDE object list
 *       (kb/04-mde-objects.tsv, type -32764) with zero missing and
 *       zero duplicate names — every legacy name maps to exactly one
 *       family;</li>
 *   <li>every report id referenced by the kb/12 route matrix resolves
 *       to a registered family (no dangling route ids).</li>
 * </ul>
 *
 * The two snapshot resource files are generated from the kb sources
 * and stay in sync by hand: when a family merges or splits, update
 * legacy-report-names-263.txt / kb12-report-route-ids.txt and this
 * test tells you exactly which name or id broke.
 */
@SpringBootTest
@ActiveProfiles("dev")
class ReportRegistryTest {

    @Autowired
    List<ReportFamily> families;

    @Test
    void registryMatchesLegacyAndKb12Snapshots() throws IOException {
        // 1. Family count is frozen at 111 until a deliberate
        //    registry change updates the snapshots and this number
        //    (111 = 107 + the round-8 banking lane family under
        //    internal/reports/banking: check register, deposits,
        //    cash drawer, bank accounts — the legacy names stay
        //    mapped to their placeholder families, zero duplicates).
        assertEquals(111, families.size(),
                "report family bean count changed; update the kb/12 "
                + "snapshot and ReportRegistryTest if intentional");

        // 2. reportId uniqueness: ReportPageController keys families
        //    by reportId, so a duplicate would silently shadow one.
        Map<String, String> ownerById = new HashMap<>();
        for (ReportFamily f : families) {
            String prev = ownerById.put(f.reportId(), f.getClass().getName());
            assertTrue(prev == null,
                    "duplicate reportId '" + f.reportId() + "' claimed by "
                    + prev + " and " + f.getClass().getName());
        }

        // 3. Legacy name coverage: every legacy report name appears in
        //    exactly one family's legacyReportNames().
        List<String> legacyNames = readSnapshot("legacy-report-names-263.txt");
        assertEquals(263, legacyNames.size(),
                "legacy report name snapshot is not 263 names");
        Set<String> expected = new TreeSet<>(legacyNames);
        assertEquals(expected.size(), legacyNames.size(),
                "legacy report name snapshot contains duplicates");

        Map<String, String> ownerByLegacyName = new TreeMap<>();
        List<String> unknown = new ArrayList<>();
        for (ReportFamily f : families) {
            for (String name : f.legacyReportNames()) {
                if (!expected.contains(name)) {
                    unknown.add(f.reportId() + " -> " + name);
                    continue;
                }
                String prev = ownerByLegacyName.put(name, f.reportId());
                assertTrue(prev == null,
                        "legacy report name '" + name + "' claimed by both "
                        + prev + " and " + f.reportId());
            }
        }
        assertTrue(unknown.isEmpty(),
                "families declare legacy names outside the 263-name "
                + "snapshot: " + unknown);
        Set<String> missing = new TreeSet<>(expected);
        missing.removeAll(ownerByLegacyName.keySet());
        assertTrue(missing.isEmpty(),
                "legacy report names not registered in any family: "
                + missing);

        // 4. kb/12 route ids all resolve to registered families.
        List<String> routeIds = readSnapshot("kb12-report-route-ids.txt");
        Set<String> known = new TreeSet<>(routeIds);
        assertEquals(known.size(), routeIds.size(),
                "kb/12 route id snapshot contains duplicates");
        Set<String> dangling = new TreeSet<>(known);
        dangling.removeAll(ownerById.keySet());
        assertTrue(dangling.isEmpty(),
                "kb/12 route ids with no registered family: " + dangling);
    }

    private static List<String> readSnapshot(String resource)
            throws IOException {
        List<String> lines = new ArrayList<>();
        try (InputStream in = ReportRegistryTest.class
                .getResourceAsStream("/" + resource)) {
            assertTrue(in != null, "missing test resource " + resource);
            String text = new String(in.readAllBytes(),
                    StandardCharsets.UTF_8);
            Set<String> seen = new LinkedHashSet<>();
            for (String line : text.split("\r?\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                assertTrue(seen.add(trimmed),
                        "duplicate entry in snapshot " + resource + ": "
                        + trimmed);
                lines.add(trimmed);
            }
        }
        return lines;
    }
}
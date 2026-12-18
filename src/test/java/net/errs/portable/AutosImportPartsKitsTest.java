package net.errs.portable;

import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** fx-import-parts-kits import proof: tblPartsKits lands in
 *  part_kit_components through the dedicated partKits() block —
 *  PartNumber (kit) / KitPartNumber (component) resolve through the
 *  parts map (an unmatched side stays in source, the clockPunches
 *  employee-resolution rule), the composite PK carries the F10
 *  seen-set (the live FLUID/+1400/2000 repeat lands keep-first —
 *  quantity 2, NOT the fabricated sum 3), Quantity=0 rows stay in
 *  source (ck_part_kit_qty), a self-reference stays in source
 *  (ck_part_kit_no_self) and UsePart carries no ERRS consumer (the
 *  WO-expansion filter has no counterpart — the flag is dropped,
 *  FX-PARTS-KITS.md RECOMMENDATION). Fixture rows 1-7 are the live
 *  research-census rows verbatim (autosdata_20260129_044001.mdb,
 *  2026-12-17: FLUID/+1400/2000 twice with quantities 2 and 1, the
 *  four +1200/99 rows at Quantity=0, FLUID/+02DATABOOK; ALL seven
 *  UsePart=false and ALL part numbers unresolvable in the live
 *  tblParts — the fixture supplies the parts so the guards are
 *  exercised on the real shapes). Runs the real importer
 *  (AutosExchange.importSnapshot) against a fresh portable store —
 *  the CLI path — like AutosImportAltVendorsTest. */
class AutosImportPartsKitsTest {

    @TempDir
    Path dir;

    private Table table(Database db, String name, String... fields)
            throws IOException {
        var b = new TableBuilder(name);
        for (String f : fields) {
            String[] pair = f.split(":");
            b.addColumn(new ColumnBuilder(pair[0],
                    pair.length == 1 ? DataType.TEXT
                            : DataType.valueOf(pair[1])));
        }
        return b.toTable(db);
    }

    /** addRowFromMap shape: nulls allowed, missing keys land null. */
    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2)
            m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    @Test
    void partKitsLandWithTheF10Guards() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // The parts the live kit rows reference (the live tblParts
            // carries NONE of them — the fixture supplies them so the
            // duplicate/zero-qty guards are exercised on the real
            // shapes) plus the guard-shape parts.
            var parts = table(db, "tblParts", "PartID", "SKUNo",
                    "PartDescription");
            for (String pid : new String[] {"FLUID", "+1400/2000",
                    "+02DATABOOK", "+1200/99", "+1200/2000",
                    "+1200/2001", "+1200/2002", "+1200/2003",
                    "SELFKIT", "ORDERKIT"})
                parts.addRowFromMap(row("PartID", pid, "SKUNo", pid,
                        "PartDescription", pid));
            // The live seven rows verbatim (ID/PartNumber/
            // KitPartNumber/Quantity/UsePart) + the guard shapes.
            var kits = table(db, "tblPartsKits", "ID:LONG",
                    "PartNumber", "KitPartNumber", "Quantity:LONG",
                    "UsePart:BOOLEAN");
            // Live rows 7-10: the +1200/99 kit at Quantity=0 —
            // ck_part_kit_qty keeps them in source.
            kits.addRowFromMap(row("ID", 7L, "PartNumber", "+1200/99",
                    "KitPartNumber", "+1200/2000", "Quantity", 0L,
                    "UsePart", false));
            kits.addRowFromMap(row("ID", 8L, "PartNumber", "+1200/99",
                    "KitPartNumber", "+1200/2001", "Quantity", 0L,
                    "UsePart", false));
            kits.addRowFromMap(row("ID", 9L, "PartNumber", "+1200/99",
                    "KitPartNumber", "+1200/2002", "Quantity", 0L,
                    "UsePart", false));
            kits.addRowFromMap(row("ID", 10L, "PartNumber", "+1200/99",
                    "KitPartNumber", "+1200/2003", "Quantity", 0L,
                    "UsePart", false));
            // Live rows 11/12: the FLUID/+1400/2000 duplicate pair
            // (quantities 2 then 1, both UsePart=false) — the F10
            // seen-set lands the first (2), never the sum (3).
            kits.addRowFromMap(row("ID", 11L, "PartNumber", "FLUID",
                    "KitPartNumber", "+1400/2000", "Quantity", 2L,
                    "UsePart", false));
            kits.addRowFromMap(row("ID", 12L, "PartNumber", "FLUID",
                    "KitPartNumber", "+1400/2000", "Quantity", 1L,
                    "UsePart", false));
            // Live row 13: FLUID/+02DATABOOK — lands.
            kits.addRowFromMap(row("ID", 13L, "PartNumber", "FLUID",
                    "KitPartNumber", "+02DATABOOK", "Quantity", 1L,
                    "UsePart", false));
            // Guard shapes: an unresolvable kit side, an
            // unresolvable component side, a self-reference
            // (ck_part_kit_no_self), a null quantity, a blank
            // component and a zero-quantity first occurrence that
            // must NOT block the valid repeat after it.
            kits.addRowFromMap(row("ID", 14L, "PartNumber", "GHOSTKIT",
                    "KitPartNumber", "FLUID", "Quantity", 1L,
                    "UsePart", true));
            kits.addRowFromMap(row("ID", 15L, "PartNumber", "FLUID",
                    "KitPartNumber", "NOSUCHCOMP", "Quantity", 1L,
                    "UsePart", true));
            kits.addRowFromMap(row("ID", 16L, "PartNumber", "SELFKIT",
                    "KitPartNumber", "SELFKIT", "Quantity", 1L,
                    "UsePart", true));
            kits.addRowFromMap(row("ID", 17L, "PartNumber", "FLUID",
                    "KitPartNumber", "+02DATABOOK", "Quantity", null,
                    "UsePart", true));
            kits.addRowFromMap(row("ID", 18L, "PartNumber", "FLUID",
                    "KitPartNumber", "   ", "Quantity", 1L,
                    "UsePart", true));
            kits.addRowFromMap(row("ID", 19L, "PartNumber", "ORDERKIT",
                    "KitPartNumber", "FLUID", "Quantity", 0L,
                    "UsePart", true));
            kits.addRowFromMap(row("ID", 20L, "PartNumber", "ORDERKIT",
                    "KitPartNumber", "FLUID", "Quantity", 5L,
                    "UsePart", true));
        }

        // The CLI import path: initialize + migrations, then import
        // for the seeded shop 1.
        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // Three rows land: FLUID/+1400/2000 (qty 2, keep-first),
            // FLUID/+02DATABOOK (qty 1) and ORDERKIT/FLUID (qty 5 —
            // the valid repeat after the zero-quantity first
            // occurrence). Everything else stays in source: the four
            // Quantity=0 live rows, the duplicate's second row, the
            // unresolvable pair, the self-reference, the null
            // quantity and the blank component.
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_kit_components",
                    rs -> rs.getLong(1)),
                    "the live defect shapes fold; only unambiguous"
                    + " associations land");
            // The duplicate pair: exactly one row, quantity 2 (the
            // first occurrence) — never the fabricated sum 3.
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_kit_components kc"
                    + " JOIN parts kp ON kp.part_id = kc.kit_part_id"
                    + " JOIN parts cp ON cp.part_id ="
                    + " kc.component_part_id"
                    + " WHERE kp.part_number = 'FLUID'"
                    + " AND cp.part_number = '+1400/2000'",
                    rs -> rs.getLong(1)),
                    "the duplicate pair lands exactly once");
            var dup = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT kc.quantity FROM part_kit_components kc"
                    + " JOIN parts kp ON kp.part_id = kc.kit_part_id"
                    + " JOIN parts cp ON cp.part_id ="
                    + " kc.component_part_id"
                    + " WHERE kp.part_number = 'FLUID'"
                    + " AND cp.part_number = '+1400/2000'",
                    rs -> rs.getBigDecimal(1));
            assertEquals(0, ((BigDecimal) dup).compareTo(m("2")),
                    "keep-first lands quantity 2, not the sum 3");
            // The zero-quantity kit never lands.
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_kit_components kc"
                    + " JOIN parts kp ON kp.part_id = kc.kit_part_id"
                    + " WHERE kp.part_number = '+1200/99'",
                    rs -> rs.getLong(1)),
                    "the four live Quantity=0 rows stay in source"
                    + " (ck_part_kit_qty)");
            // The self-reference never lands.
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_kit_components kc"
                    + " JOIN parts kp ON kp.part_id = kc.kit_part_id"
                    + " JOIN parts cp ON cp.part_id ="
                    + " kc.component_part_id"
                    + " WHERE kp.part_number = 'SELFKIT'",
                    rs -> rs.getLong(1)),
                    "the self-reference stays in source"
                    + " (ck_part_kit_no_self)");
            // The unresolvable/blank/null shapes never land.
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_kit_components kc"
                    + " JOIN parts cp ON cp.part_id ="
                    + " kc.component_part_id"
                    + " WHERE cp.part_number = 'NOSUCHCOMP'",
                    rs -> rs.getLong(1)));
            // The valid repeat after a zero-quantity first occurrence
            // lands with its own quantity.
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb
                    .querySingle(c,
                            "SELECT kc.quantity FROM part_kit_components"
                            + " kc JOIN parts kp ON kp.part_id ="
                            + " kc.kit_part_id WHERE kp.part_number ="
                            + " 'ORDERKIT'", rs -> rs.getBigDecimal(1)))
                    .compareTo(m("5")),
                    "a zero-quantity first occurrence does not block"
                    + " the valid repeat");
            // No external_record_links (the part_groups/part_aliases
            // precedent: sync() only walks the TABLES mappings).
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE external_table = 'tblPartsKits'",
                    rs -> rs.getLong(1)));
        }
    }
}
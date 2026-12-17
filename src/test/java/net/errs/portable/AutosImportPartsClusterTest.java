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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parts-cluster import mapping proof: the legacy tblParts supply
 *  columns the Part Search datasheet reads. Vendor + unit cost land
 *  in vendor_parts, RetailPrice A–D against the seeded shop price
 *  levels in part_prices, OnHand as an opening inventory movement
 *  (the derived on-hand is a movement sum), tblPartGroup in
 *  part_groups, tblPartsAlt in part_aliases, and the direct
 *  quantity/charge columns on parts. Runs the real importer
 *  (AutosExchange.importSnapshot) against a fresh portable store —
 *  the CLI path — with the portable-v1 seeded shop-1 MAIN location.
 */
class AutosImportPartsClusterTest {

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

    @Test
    void partsClusterImports() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The three required tables may be empty (key columns
            // only); the parts cluster carries the fixtures.
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status", "Type");
            table(db, "tblVendors", "VendorID", "CompanyName",
                    "ContactName", "Phone", "email", "Address", "City",
                    "State", "Zip", "Comments")
                    .addRow("V1", "Fleet Fittings", null, null, null,
                            null, null, null, null, null);
            var parts = table(db, "tblParts",
                    "PartID", "VedorID", "GroupID", "PartDescription",
                    "SKUNo", "Stock:BOOLEAN", "IsTire:BOOLEAN",
                    "PartTaxable:BOOLEAN", "MinQuan:LONG",
                    "ReorderQuan:LONG", "OnHand:DOUBLE", "UnitPrice:MONEY",
                    "RetailPrice:MONEY", "RetailPriceB:MONEY",
                    "RetailPriceC:MONEY", "RetailPriceD:MONEY",
                    "HazWaste:MONEY", "FET:MONEY", "CoreDep:MONEY",
                    "Location", "TireSize", "Comments");
            // Stocked part: exact MAIN location, vendor, cost, retail,
            // quantities and charges.
            parts.addRow("P-100", "V1", "G-FLEET", "Fleet filter",
                    "SKU-100", true, false, true, 5L, 10L, 7.0,
                    new BigDecimal("6.0000"), new BigDecimal("12.0000"),
                    new BigDecimal("11.0000"), null, null,
                    new BigDecimal("1.5000"), new BigDecimal("0.2500"),
                    new BigDecimal("20.0000"), "MAIN", null, null);
            // Bare part: no vendor, no stock, no prices — only the
            // base carries land.
            parts.addRow("P-200", null, null, "Bare part", null,
                    true, false, true, null, null, 0.0, null, null,
                    null, null, null, null, null, null, "", null, null);
            // Stocked part whose legacy Location code ERRS lacks —
            // the quantity falls back to the shop MAIN location.
            parts.addRow("P-300", null, null, "Shelf fitting", null,
                    true, false, true, null, null, 2.0, null, null,
                    null, null, null, null, null, null,
                    "FITTING SHELF GM5102025", null, null);
            var alts = table(db, "tblPartsAlt",
                    "LineNo:LONG", "PartID", "AltNumber", "SKUNumber");
            alts.addRow(1L, "P-100", "ALT-100", null);
            alts.addRow(2L, "P-100", "ALT-101", "SKU-ALT");
            // Orphan alt (part not in the MDB) stays in source.
            alts.addRow(3L, "GHOST", "ORPHAN-1", null);
            // Legacy repeats: the same AltNumber twice for one part,
            // and an AltNumber equalling another row's SKUNumber.
            // uq_part_alias would reject both; the importer must skip.
            alts.addRow(4L, "P-100", "ALT-100", null);
            alts.addRow(5L, "P-100", "SKU-ALT", null);
            table(db, "tblPartGroup",
                    "GroupID", "Upadate:BOOLEAN", "Description",
                    "UseMarkup:BOOLEAN", "Min1:MONEY", "Max1:MONEY",
                    "Percent1:DOUBLE", "Min2:MONEY", "Max2:MONEY",
                    "Percent2:DOUBLE", "Min3:MONEY", "Max3:MONEY",
                    "Percent3:DOUBLE", "Min4:MONEY", "Max4:MONEY",
                    "Percent4:DOUBLE", "Min5:MONEY", "Max5:MONEY",
                    "Percent5:DOUBLE", "BPrice:DOUBLE", "CPrice:DOUBLE",
                    "DPrice:DOUBLE")
                    .addRow("G-FLEET", false, "Fleet Parts", true,
                            new BigDecimal("0.0000"),
                            new BigDecimal("100.0000"),
                            new BigDecimal("2.5"),
                            null, null, null, null, null, null,
                            null, null, null, null, null, null,
                            new BigDecimal("1.0"), null, null);
        }

        // The CLI import path: initialize + migrations, then import
        // for the seeded shop 1 (portable-v1 seeds MAIN there).
        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // Direct parts carries.
            var p100 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT minimum_quantity, reorder_quantity,"
                    + " hazardous_charge, federal_excise_tax, core_charge"
                    + " FROM parts WHERE part_number = 'P-100'",
                    rs -> new Object[] {rs.getBigDecimal(1),
                            rs.getBigDecimal(2), rs.getBigDecimal(3),
                            rs.getBigDecimal(4), rs.getBigDecimal(5)});
            assertEquals(0, ((BigDecimal) p100[0]).compareTo(
                    new BigDecimal("5")), "MinQuan -> minimum_quantity");
            assertEquals(0, ((BigDecimal) p100[1]).compareTo(
                    new BigDecimal("10")), "ReorderQuan -> reorder_quantity");
            assertEquals(0, ((BigDecimal) p100[2]).compareTo(
                    new BigDecimal("1.50")), "HazWaste -> hazardous_charge");
            assertEquals(0, ((BigDecimal) p100[3]).compareTo(
                    new BigDecimal("0.25")), "FET -> federal_excise_tax");
            assertEquals(0, ((BigDecimal) p100[4]).compareTo(
                    new BigDecimal("20.00")), "CoreDep -> core_charge");

            // Vendor link + unit cost (one row per legacy VedorID).
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM vendor_parts",
                    rs -> rs.getLong(1)), "only vendor-linked parts land");
            var vp = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT v.name, vp.last_unit_cost FROM vendor_parts vp"
                    + " JOIN vendors v ON v.vendor_id = vp.vendor_id"
                    + " JOIN parts p ON p.part_id = vp.part_id"
                    + " WHERE p.part_number = 'P-100'",
                    rs -> new Object[] {rs.getString(1),
                            rs.getBigDecimal(2)});
            assertEquals("Fleet Fittings", vp[0],
                    "the vendor resolves through the vendor mapping");
            assertEquals(0, ((BigDecimal) vp[1]).compareTo(
                    new BigDecimal("6.00")), "UnitPrice -> last_unit_cost");

            // Price levels A–D + retail prices.
            assertEquals(4L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM price_levels"
                    + " WHERE shop_id = 1", rs -> rs.getLong(1)),
                    "the import seeds the shop A–D price levels");
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_prices pp"
                    + " JOIN parts p ON p.part_id = pp.part_id"
                    + " WHERE p.part_number = 'P-100'",
                    rs -> rs.getLong(1)),
                    "only non-null retail prices land (A + B)");
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT pp.unit_price FROM part_prices pp"
                    + " JOIN parts p ON p.part_id = pp.part_id"
                    + " JOIN price_levels pl ON pl.price_level_id ="
                    + " pp.price_level_id WHERE p.part_number = 'P-100'"
                    + " AND pl.code = 'A'",
                    rs -> rs.getBigDecimal(1))).compareTo(
                    new BigDecimal("12.00")), "RetailPrice -> level A");
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT pp.unit_price FROM part_prices pp"
                    + " JOIN parts p ON p.part_id = pp.part_id"
                    + " JOIN price_levels pl ON pl.price_level_id ="
                    + " pp.price_level_id WHERE p.part_number = 'P-100'"
                    + " AND pl.code = 'B'",
                    rs -> rs.getBigDecimal(1))).compareTo(
                    new BigDecimal("11.00")), "RetailPriceB -> level B");

            // Opening on-hand movements (exact MAIN + fallback).
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM inventory_movements",
                    rs -> rs.getLong(1)),
                    "zero OnHand stays out; the rest open a balance");
            var mv = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT m.quantity_change, m.movement_kind,"
                    + " m.unit_cost, m.reference, sl.code"
                    + " FROM inventory_movements m"
                    + " JOIN parts p ON p.part_id = m.part_id"
                    + " JOIN stock_locations sl"
                    + " ON sl.stock_location_id = m.stock_location_id"
                    + " WHERE p.part_number = 'P-100'",
                    rs -> new Object[] {rs.getBigDecimal(1),
                            rs.getString(2), rs.getBigDecimal(3),
                            rs.getString(4), rs.getString(5)});
            assertEquals(0, ((BigDecimal) mv[0]).compareTo(
                    new BigDecimal("7")), "OnHand -> quantity_change");
            assertEquals("adjustment", mv[1]);
            assertEquals(0, ((BigDecimal) mv[2]).compareTo(
                    new BigDecimal("6.00")), "the movement carries the cost");
            assertEquals("mdb-import", mv[3]);
            assertEquals("MAIN", mv[4], "legacy MAIN matches exactly");
            // The derived on-hand (the Part Search column shape):
            // movement sums scoped to the shop's locations.
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COALESCE(SUM(m.quantity_change), 0)"
                    + " FROM inventory_movements m JOIN stock_locations sl"
                    + " ON sl.stock_location_id = m.stock_location_id"
                    + " JOIN parts p ON p.part_id = m.part_id"
                    + " WHERE p.part_number = 'P-300' AND sl.shop_id = 1",
                    rs -> rs.getBigDecimal(1))).compareTo(
                    new BigDecimal("2")),
                    "an unmatched legacy Location falls back to MAIN");

            // Group master.
            var g = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT description, use_markup, percent1, min2,"
                    + " b_price FROM part_groups"
                    + " WHERE group_id = 'G-FLEET' AND shop_id = 1",
                    rs -> new Object[] {rs.getString(1),
                            rs.getBoolean(2), rs.getBigDecimal(3),
                            rs.getBigDecimal(4), rs.getBigDecimal(5)});
            assertEquals("Fleet Parts", g[0]);
            assertTrue((Boolean) g[1], "UseMarkup -> use_markup");
            assertEquals(0, ((BigDecimal) g[2]).compareTo(
                    new BigDecimal("2.5")), "Percent1 carries");
            assertEquals(0, ((BigDecimal) g[3]).compareTo(BigDecimal.ZERO),
                    "null tier columns coalesce to 0");
            assertEquals(0, ((BigDecimal) g[4]).compareTo(
                    new BigDecimal("1.0")), "BPrice -> b_price");

            // Alternate numbers (both kinds + the orphan stays out).
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_aliases al"
                    + " JOIN parts p ON p.part_id = al.part_id"
                    + " WHERE p.part_number = 'P-100'",
                    rs -> rs.getLong(1)),
                    "both alt rows land, the second adds its sku alias");
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_aliases"
                    + " WHERE alternate_number = 'SKU-ALT'"
                    + " AND alias_kind = 'sku'", rs -> rs.getLong(1)),
                    "SKUNumber lands as kind sku");
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM part_aliases"
                    + " WHERE alternate_number = 'ORPHAN-1'",
                    rs -> rs.getLong(1)),
                    "orphan alts stay in source");
        }
    }
}
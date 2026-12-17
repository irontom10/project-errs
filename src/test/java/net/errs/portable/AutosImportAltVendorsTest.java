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

/** Alternate-vendor import mapping proof: tblPartsAltVendors lands
 *  in vendor_parts through the dedicated block — PartNumber/VendorID
 *  resolve through the parts/vendors maps (an orphan on either side
 *  or a blank VendorID stays in source; vendor_id/part_id are NOT
 *  NULL), the legacy PartNumber lands as vendor_part_number, and
 *  duplicate (vendor, part) price-history rows collapse to the
 *  highest LineNo with null costs coalescing to 0 (the Python
 *  reference's uq_vendor_part/money4 rules). No
 *  external_record_links entries (the part_aliases precedent). Runs
 *  the real importer (AutosExchange.importSnapshot) against a fresh
 *  portable store — the CLI path — like AutosImportCannedJobsTest. */
class AutosImportAltVendorsTest {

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
    void altVendorRowsCollapseToTheLatestLineNo() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // No VedorID column: partSupply adds no vendor_parts row,
            // so every asserted row comes from tblPartsAltVendors.
            var parts = table(db, "tblParts", "PartID", "SKUNo",
                    "PartDescription");
            parts.addRowFromMap(row("PartID", "1061", "SKUNo", "1061",
                    "PartDescription", "WIDGET"));
            parts.addRowFromMap(row("PartID", "26019660", "SKUNo",
                    "26019660", "PartDescription", "GIZMO"));
            parts.addRowFromMap(row("PartID", "FLUID", "SKUNo", "FLUID",
                    "PartDescription", "FLUID"));
            var vendors = table(db, "tblVendors", "VendorID",
                    "CompanyName");
            vendors.addRowFromMap(row("VendorID", "024430",
                    "CompanyName", "PARTS CO"));
            vendors.addRowFromMap(row("VendorID", "024",
                    "CompanyName", "OTHER CO"));
            // snap20 shapes (LineNo/PartNumber/VendorID/Cost): the
            // (024430, 1061) key carries three price-history rows —
            // LineNo 1 and 10 lose to 11 — and the (024, 26019660)
            // key collapses a null-cost LineNo 20 over LineNo 12
            // (null coalesces to 0). The FLUID row pins the PartNumber
            // trim. Skips: a null VendorID (orphan), a GHOSTPART
            // (orphan part) and a blank VendorID.
            var alt = table(db, "tblPartsAltVendors", "LineNo:LONG",
                    "PartNumber", "VendorID", "Cost:MONEY");
            alt.addRowFromMap(row("LineNo", 1L, "PartNumber", "1061",
                    "VendorID", "024430", "Cost", m("5.00")));
            alt.addRowFromMap(row("LineNo", 2L, "PartNumber", "1061",
                    "VendorID", null, "Cost", m("5.00")));
            alt.addRowFromMap(row("LineNo", 3L, "PartNumber", "GHOSTPART",
                    "VendorID", "024430", "Cost", m("5.00")));
            alt.addRowFromMap(row("LineNo", 10L, "PartNumber", "1061",
                    "VendorID", "024430", "Cost", m("9.00")));
            alt.addRowFromMap(row("LineNo", 11L, "PartNumber", "1061",
                    "VendorID", "024430", "Cost", m("6.00")));
            alt.addRowFromMap(row("LineNo", 12L, "PartNumber", "26019660",
                    "VendorID", "024", "Cost", m("7.50")));
            alt.addRowFromMap(row("LineNo", 20L, "PartNumber", "26019660",
                    "VendorID", "024", "Cost", null));
            alt.addRowFromMap(row("LineNo", 40L, "PartNumber", " FLUID ",
                    "VendorID", "024", "Cost", m("2.00")));
            alt.addRowFromMap(row("LineNo", 41L, "PartNumber", "FLUID",
                    "VendorID", "", "Cost", m("2.00")));
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // 3 keys land: the null-VendorID, GHOSTPART and blank-
            // VendorID rows stay in source; the two extra
            // (024430, 1061) rows collapse into LineNo 11.
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM vendor_parts",
                    rs -> rs.getLong(1)));

            // the highest LineNo wins: 6.00 (LineNo 11), not 5.00
            // (LineNo 1) or 9.00 (LineNo 10).
            var w = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT vp.vendor_part_number, vp.last_unit_cost,"
                    + " v.vendor_code, p.part_number"
                    + " FROM vendor_parts vp"
                    + " JOIN vendors v ON v.vendor_id = vp.vendor_id"
                    + " JOIN parts p ON p.part_id = vp.part_id"
                    + " WHERE vp.vendor_part_number = '1061'",
                    rs -> new Object[] {rs.getString(1),
                            rs.getBigDecimal(2), rs.getString(3),
                            rs.getString(4)});
            assertEquals("024430", w[2], "VendorID resolves to the vendor");
            assertEquals("1061", w[3]);
            assertEquals(0, ((BigDecimal) w[1]).compareTo(m("6.00")),
                    "duplicate (vendor, part) collapses to the latest"
                    + " LineNo");

            // the null-cost LineNo 20 wins over LineNo 12 and
            // coalesces to 0 (the money4 default).
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb
                    .querySingle(c,
                            "SELECT last_unit_cost FROM vendor_parts"
                            + " WHERE vendor_part_number = '26019660'",
                            rs -> rs.getBigDecimal(1)))
                    .compareTo(BigDecimal.ZERO),
                    "null cost coalesces to 0 at the highest LineNo");

            // the PartNumber trim lands the clean vendor_part_number.
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb
                    .querySingle(c,
                            "SELECT last_unit_cost FROM vendor_parts"
                            + " WHERE vendor_part_number = 'FLUID'",
                            rs -> rs.getBigDecimal(1)))
                    .compareTo(m("2.00")));

            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE external_table = 'tblPartsAltVendors'",
                    rs -> rs.getLong(1)));
        }
    }
}
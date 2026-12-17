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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Labor-master import mapping proof: tblLaborTrackTypes lands in
 *  labor_track_types (composite-PK dedicated block, F10 seen-set),
 *  tblLaborTypes lands in labor_codes (generic TABLES loop) with the
 *  LaborRateA–D tiers in labor_prices against the seeded A–D price
 *  levels, LaborTrackID resolves as free text against the shop's
 *  tracks (dangling refs tolerated, as legacy), and the WO line's
 *  LaborTypeID resolves through work_order_labor.labor_code_id.
 *  Runs the real importer (AutosExchange.importSnapshot) against a
 *  fresh portable store — the CLI path — like
 *  AutosImportPartsClusterTest. */
class AutosImportLaborTypesTest {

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

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    @Test
    void laborTypesAndTracksImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The three required tables may be empty; this fixture
            // lands one customer + WO so the labor line resolves.
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName")
                    .addRow(43, "Alpha");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status").addRow("17950", 43, "Completed");

            // Track master: one full row, one exact repeat and one
            // case variant (unicode_ci PK — the F10 seen-set must
            // collapse both), plus a distinct row carrying account +
            // rate.
            var tracks = table(db, "tblLaborTrackTypes",
                    "LaborTrackID", "LaborDesc", "Account",
                    "LaborRate:MONEY");
            tracks.addRow("TRK-A", "Engine Work", null, m("0.0000"));
            tracks.addRow("TRK-A", "Engine Work", null, m("0.0000"));
            tracks.addRow("trk-a", "engine work", null, m("0.0000"));
            tracks.addRow("TRK-B", "Body Work", "LA-4000",
                    m("12.5000"));

            // Labor types: the full carry (the corpus LATHE/MILL row —
            // tier D is the $135.00 the WO labor dropdown showed), a
            // blank-track row with zero/negative/null tiers, a dangling
            // track ref, and the blank-Title skip shape ('PMI-A', as
            // snap20's third skipped row).
            var types = table(db, "tblLaborTypes",
                    "LaborTypeID", "LaborTrackID", "Title", "Desciption",
                    "LaborRateA:MONEY", "LaborRateB:MONEY",
                    "LaborRateC:MONEY", "LaborRateD:MONEY",
                    "Taxable:BOOLEAN", "Hours:DOUBLE");
            types.addRow("100", "TRK-A",
                    "MACHINE/FAB WORK, LATHE/MILL", "Lathe and mill work",
                    m("85.0000"), m("100.0000"), m("105.0000"),
                    m("135.0000"), true, 1.0);
            types.addRow("101", "", "Oil Change", "Drain and refill",
                    m("50.0000"), m("0.0000"), m("-5.0000"), null,
                    false, null);
            types.addRow("102", "GHOST-TRK", "Transmission Rebuild", null,
                    null, null, null, null, true, 2.5);
            types.addRow("PMI-A", "", "", null, m("99.0000"), null, null,
                    null, true, null);

            // WO labor lines: the mapped code resolves; a blank-Title
            // type ('72', skipped at labor_codes) and an unknown code
            // stay NULL.
            var labor = table(db, "tblWOLabor",
                    "LaborID:LONG", "WorkOrderID", "LaborTypeID",
                    "Description", "LaborRate:MONEY",
                    "LaborTaxable:BOOLEAN", "LWarranty:BOOLEAN",
                    "LComp:BOOLEAN");
            labor.addRow(45L, "17950", "100", "Lathe work",
                    m("85.0000"), true, false, false);
            labor.addRow(46L, "17950", "72", "Orphan type",
                    m("85.0000"), false, false, false);
            labor.addRow(47L, "17950", "9999", "Unknown type", null,
                    false, false, false);
        }

        // The CLI import path: initialize + migrations, then import
        // for the seeded shop 1 (portable-v1 seeds A–D at import).
        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // ---- labor_track_types: rows land, repeats skip ----
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM labor_track_types"
                    + " WHERE shop_id = 1", rs -> rs.getLong(1)),
                    "the exact repeat and the case variant collapse");
            var ta = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT description, account, labor_rate"
                    + " FROM labor_track_types"
                    + " WHERE shop_id = 1 AND track_id = 'TRK-A'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getBigDecimal(3)});
            assertEquals("Engine Work", ta[0]);
            assertEquals("", ta[1], "null account coalesces to ''");
            assertEquals(0, ((BigDecimal) ta[2]).compareTo(BigDecimal.ZERO),
                    "legacy zero rate carries as 0");
            var tb = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT description, account, labor_rate"
                    + " FROM labor_track_types"
                    + " WHERE shop_id = 1 AND track_id = 'TRK-B'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getBigDecimal(3)});
            assertEquals("Body Work", tb[0]);
            assertEquals("LA-4000", tb[1], "Account carries");
            assertEquals(0, ((BigDecimal) tb[2]).compareTo(m("12.5000")),
                    "LaborRate carries");

            // ---- labor_codes: generic-loop mapping ----
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM labor_codes",
                    rs -> rs.getLong(1)),
                    "PMI-A (blank Title) stays in source");
            var c100 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT title, description, default_hours, taxable,"
                    + " active, track_id FROM labor_codes"
                    + " WHERE code = '100'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getBigDecimal(3), rs.getBoolean(4),
                            rs.getBoolean(5), rs.getString(6)});
            assertEquals("MACHINE/FAB WORK, LATHE/MILL", c100[0]);
            assertEquals("Lathe and mill work", c100[1],
                    "the typo'd Desciption column maps");
            assertEquals(0, ((BigDecimal) c100[2]).compareTo(m("1.000")),
                    "Hours -> default_hours DECIMAL(10,3)");
            assertTrue((Boolean) c100[3], "Taxable carries");
            assertTrue((Boolean) c100[4], "imported codes are active");
            assertEquals("TRK-A", c100[5], "LaborTrackID -> track_id");
            var c101 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT default_hours, taxable, track_id"
                    + " FROM labor_codes WHERE code = '101'",
                    rs -> new Object[] {rs.getBigDecimal(1),
                            rs.getBoolean(2), rs.getString(3)});
            assertNull(c101[0], "null Hours stays null");
            assertEquals(false, c101[1]);
            assertNull(c101[2], "blank track stays unset");

            // ---- links: one per landed legacy row ----
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'labor_code'"
                    + " AND external_table = 'tblLaborTypes'",
                    rs -> rs.getLong(1)));
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'labor_code'"
                    + " AND external_id = 'PMI-A'", rs -> rs.getLong(1)),
                    "the skipped row gets no link");

            // ---- labor_prices: tiers A–D, zero/negative/null out ----
            assertEquals(4L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM labor_prices lp"
                    + " JOIN labor_codes lc ON lc.labor_code_id ="
                    + " lp.labor_code_id WHERE lc.code = '100'",
                    rs -> rs.getLong(1)),
                    "all four tiers land for the full row");
            assertEquals(0, ((BigDecimal) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT lp.hourly_rate FROM labor_prices lp"
                    + " JOIN labor_codes lc ON lc.labor_code_id ="
                    + " lp.labor_code_id"
                    + " JOIN price_levels pl ON pl.price_level_id ="
                    + " lp.price_level_id WHERE lc.code = '100'"
                    + " AND pl.code = 'D'", rs -> rs.getBigDecimal(1)))
                    .compareTo(m("135.0000")),
                    "LaborRateD is the WO dropdown's $135.00");
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM labor_prices lp"
                    + " JOIN labor_codes lc ON lc.labor_code_id ="
                    + " lp.labor_code_id WHERE lc.code = '101'",
                    rs -> rs.getLong(1)),
                    "zero tier unset, negative tier out, null tier out");
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM labor_prices lp"
                    + " JOIN labor_codes lc ON lc.labor_code_id ="
                    + " lp.labor_code_id WHERE lc.code = '102'",
                    rs -> rs.getLong(1)),
                    "all-null tiers land nothing");

            // ---- track FK resolves (the LaborService join shape) ----
            assertEquals("Engine Work", net.errs.engine.EngineDb.querySingle(
                    c, "SELECT t.description FROM labor_codes lc"
                    + " LEFT JOIN labor_track_types t"
                    + " ON t.track_id = lc.track_id AND t.shop_id = 1"
                    + " WHERE lc.code = '100'", rs -> rs.getString(1)),
                    "the track reference resolves against the shop's tracks");
            assertNull(net.errs.engine.EngineDb.querySingle(c,
                    "SELECT t.description FROM labor_codes lc"
                    + " LEFT JOIN labor_track_types t"
                    + " ON t.track_id = lc.track_id AND t.shop_id = 1"
                    + " WHERE lc.code = '102'", rs -> rs.getString(1)),
                    "a dangling track ref stays free text (legacy)");

            // ---- work_order_labor.labor_code_id resolves ----
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM work_order_labor wl"
                    + " JOIN labor_codes lc ON lc.labor_code_id ="
                    + " wl.labor_code_id WHERE lc.code = '100'",
                    rs -> rs.getLong(1)),
                    "the line's LaborTypeID resolves through the mapping");
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM work_order_labor"
                    + " WHERE labor_code_id IS NULL", rs -> rs.getLong(1)),
                    "skipped and unknown codes stay NULL");
        }
    }
}
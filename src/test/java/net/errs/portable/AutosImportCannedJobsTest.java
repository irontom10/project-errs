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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Canned-job import mapping proof: tblCanedHeader lands in
 *  canned_jobs (generic TABLES loop; code carries the legacy
 *  CanedID, blank-Name rows stay in source, legacy zero years
 *  stay unset), tblCanedParts/tblCanedLabor land in
 *  canned_job_lines as the legacy line-kind split (part lines /
 *  labor lines) through the dedicated F10 seen-set block; the
 *  legacy LineNo carries over verbatim (a single global sequence
 *  shared by both tables — zero (CanedID, LineNo) collisions in
 *  snap20), part_id/labor_code_id resolve through the parts and
 *  labor_codes mappings, and zero-quantity lines stay in source
 *  (ck_canned_job_line_qty). Runs the real importer
 *  (AutosExchange.importSnapshot) against a fresh portable store —
 *  the CLI path — like AutosImportLaborTypesTest. */
class AutosImportCannedJobsTest {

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
    void cannedJobsAndLinesImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The three required tables may be empty; the parts and
            // labor-type fixtures give the line FKs something to
            // resolve against (snap20 shapes: part '1515'/'3358'
            // are the tblCanedParts rows, labor type '100' the
            // frmCannedLabor cbo source).
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            var parts = table(db, "tblParts", "PartID", "SKUNo",
                    "Comments", "TireSize", "PartDescription",
                    "Stock:BOOLEAN", "IsTire:BOOLEAN",
                    "PartTaxable:BOOLEAN", "GroupID", "MinQuan:DOUBLE",
                    "ReorderQuan:DOUBLE", "HazWaste:DOUBLE",
                    "FET:DOUBLE", "CoreDep:DOUBLE", "VedorID:LONG",
                    "RetailPrice:MONEY", "RetailPriceB:MONEY",
                    "RetailPriceC:MONEY", "RetailPriceD:MONEY",
                    "OnHand:DOUBLE", "Location");
            parts.addRowFromMap(row("PartID", "1515", "SKUNo", "1515",
                    "PartDescription", "OIL FILTER"));
            parts.addRowFromMap(row("PartID", "3358", "SKUNo", "3358",
                    "PartDescription", "FUEL FILTER"));
            var types = table(db, "tblLaborTypes", "LaborTypeID",
                    "LaborTrackID", "Title", "Desciption",
                    "LaborRateA:MONEY", "LaborRateB:MONEY",
                    "LaborRateC:MONEY", "LaborRateD:MONEY",
                    "Taxable:BOOLEAN", "Hours:DOUBLE");
            types.addRowFromMap(row("LaborTypeID", "100", "Title",
                    "MACHINE/FAB WORK"));

            // Header fixture (the legacy trio's full column lists,
            // kb/03): a null-year job (snap20 'D1'), a zero-year job
            // (snap20 '161991A' — 0 = legacy "no year"), a full-year
            // job ('TUG PMI - B' shape), a blank-Name row (the
            // frmCannedJobs add form requires Description AND Name,
            // corpus:78097 — stays in source) and an inverted-range
            // row (ck_canned_job_year would trip mid-transaction —
            // stays in source).
            var header = table(db, "tblCanedHeader", "CanedID:LONG",
                    "Desc", "Name", "Make", "Model", "EarlyYear:LONG",
                    "LateYear:LONG");
            header.addRowFromMap(row("CanedID", 45L, "Name", "D1",
                    "Desc", "DOLLY PMI"));
            header.addRowFromMap(row("CanedID", 55L, "Name", "161991A",
                    "Desc", "161991PMIA", "Make", "ABBY",
                    "Model", "1260AB", "EarlyYear", 0L, "LateYear", 0L));
            header.addRowFromMap(row("CanedID", 60L, "Name", "TUGPMI-A",
                    "Make", "TRILECTRON", "Model", "90T400",
                    "EarlyYear", 1995L, "LateYear", 1999L));
            header.addRowFromMap(row("CanedID", 61L, "Name", "",
                    "Desc", "NO NAME JOB"));
            header.addRowFromMap(row("CanedID", 62L, "Name", "INVERTED",
                    "EarlyYear", 1999L, "LateYear", 1995L));

            // Part lines: two resolvable, one dangling PartID, one
            // null description (coalesces to ''), a zero-quantity
            // row (ck_canned_job_line_qty — stays in source), an
            // exact repeat (F10 seen-set skip) and an orphan job.
            var partLines = table(db, "tblCanedParts", "LineNo:LONG",
                    "CanedID:LONG", "PartID", "PartDescription",
                    "Quantity:DOUBLE", "Price:MONEY", "FET:MONEY",
                    "CoreDep:MONEY", "CoreAveCost:MONEY",
                    "HazWasteCharge:MONEY", "GroupID",
                    "PartTaxable:BOOLEAN", "CoreTaxable:BOOLEAN",
                    "HazWasTaxable:BOOLEAN");
            partLines.addRowFromMap(row("LineNo", 42L, "CanedID", 55L,
                    "PartID", "1515", "PartDescription", "FILTER,OIL",
                    "Quantity", 1.0, "Price", m("17.08")));
            partLines.addRowFromMap(row("LineNo", 43L, "CanedID", 55L,
                    "PartID", "3358", "PartDescription", "FILTER,FUEL",
                    "Quantity", 1.0, "Price", m("25.58")));
            partLines.addRowFromMap(row("LineNo", 44L, "CanedID", 55L,
                    "PartID", "9999", "PartDescription", "GHOST PART",
                    "Quantity", 2.0, "Price", m("5.00")));
            partLines.addRowFromMap(row("LineNo", 45L, "CanedID", 55L,
                    "PartID", "1515", "Quantity", 1.0,
                    "Price", m("1.00")));
            partLines.addRowFromMap(row("LineNo", 46L, "CanedID", 55L,
                    "PartID", "1515", "PartDescription", "ZERO QTY",
                    "Quantity", 0.0, "Price", m("1.00")));
            partLines.addRowFromMap(row("LineNo", 42L, "CanedID", 55L,
                    "PartID", "1515", "PartDescription", "FILTER,OIL",
                    "Quantity", 1.0, "Price", m("17.08")));
            partLines.addRowFromMap(row("LineNo", 47L, "CanedID", 999L,
                    "PartID", "1515", "PartDescription", "ORPHAN",
                    "Quantity", 1.0, "Price", m("1.00")));

            // Labor lines: the frmCannedLabor shape (corpus:9849).
            // A resolvable type, a dangling type, a zero-EstTime row
            // (ck_canned_job_line_qty — stays in source), an exact
            // repeat, a cross-table LineNo collision with part line
            // 45 of the same job (uq_canned_job_line — F10 skip)
            // and an orphan job.
            var laborLines = table(db, "tblCanedLabor", "LineNo:LONG",
                    "CanedID:LONG", "LaborTypeID", "Description",
                    "EstTime:DOUBLE", "LaborType", "LaborRate:MONEY",
                    "LaborTotal:MONEY", "LaborTaxable:BOOLEAN");
            laborLines.addRowFromMap(row("LineNo", 72L, "CanedID", 55L,
                    "LaborTypeID", "100", "Description", "Lathe work",
                    "EstTime", 0.5, "LaborType", "A", "LaborRate",
                    m("85.00"), "LaborTotal", m("42.50"),
                    "LaborTaxable", true));
            laborLines.addRowFromMap(row("LineNo", 73L, "CanedID", 55L,
                    "LaborTypeID", "9999", "Description", "GHOST LABOR",
                    "EstTime", 1.0, "LaborType", "A", "LaborRate",
                    m("50.00"), "LaborTotal", m("50.00"),
                    "LaborTaxable", false));
            laborLines.addRowFromMap(row("LineNo", 74L, "CanedID", 55L,
                    "LaborTypeID", "100", "Description", "ZERO HOURS",
                    "EstTime", 0.0, "LaborType", "A", "LaborRate",
                    m("85.00"), "LaborTotal", m("0.00"),
                    "LaborTaxable", true));
            laborLines.addRowFromMap(row("LineNo", 72L, "CanedID", 55L,
                    "LaborTypeID", "100", "Description", "Lathe work",
                    "EstTime", 0.5, "LaborType", "A", "LaborRate",
                    m("85.00"), "LaborTotal", m("42.50"),
                    "LaborTaxable", true));
            laborLines.addRowFromMap(row("LineNo", 45L, "CanedID", 55L,
                    "LaborTypeID", "100", "Description", "COLLIDE",
                    "EstTime", 1.0, "LaborType", "A", "LaborRate",
                    m("85.00"), "LaborTotal", m("85.00"),
                    "LaborTaxable", true));
            laborLines.addRowFromMap(row("LineNo", 75L, "CanedID", 999L,
                    "LaborTypeID", "100", "Description", "ORPHAN",
                    "EstTime", 1.0, "LaborType", "A", "LaborRate",
                    m("85.00"), "LaborTotal", m("85.00"),
                    "LaborTaxable", true));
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
            // ---- canned_jobs: generic-loop mapping ----
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM canned_jobs",
                    rs -> rs.getLong(1)),
                    "blank-Name (61) and inverted-year (62) stay in source");
            var j45 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT code, name, description, manufacturer, model,"
                    + " year_from, year_to, active FROM canned_jobs"
                    + " WHERE code = '45'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getObject(6),
                            rs.getObject(7), rs.getBoolean(8)});
            assertEquals("D1", j45[1], "the legacy Name is the job name");
            assertEquals("DOLLY PMI", j45[2]);
            assertNull(j45[3], "null Make stays null");
            assertNull(j45[5], "null EarlyYear stays null");
            assertTrue((Boolean) j45[7], "imported jobs are active");
            var j55 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT manufacturer, model, year_from, year_to"
                    + " FROM canned_jobs WHERE code = '55'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getObject(3), rs.getObject(4)});
            assertEquals("ABBY", j55[0]);
            assertEquals("1260AB", j55[1]);
            assertNull(j55[2], "legacy zero year stays unset");
            assertNull(j55[3], "legacy zero year stays unset");
            var j60 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT description, year_from, year_to"
                    + " FROM canned_jobs WHERE code = '60'",
                    rs -> new Object[] {rs.getString(1),
                            rs.getObject(2), rs.getObject(3)});
            assertNull(j60[0], "null Desc stays null (TEXT nullable)");
            assertEquals(1995, ((Number) j60[1]).intValue());
            assertEquals(1999, ((Number) j60[2]).intValue());

            // ---- links: one per landed legacy header ----
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'canned_job'"
                    + " AND external_table = 'tblCanedHeader'",
                    rs -> rs.getLong(1)));

            // ---- canned_job_lines: the legacy line-kind split ----
            assertEquals(6L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM canned_job_lines",
                    rs -> rs.getLong(1)),
                    "zero-qty, zero-hours, repeats and orphans stay in source");
            assertEquals(4L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM canned_job_lines"
                    + " WHERE line_kind = 'part'", rs -> rs.getLong(1)));
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM canned_job_lines"
                    + " WHERE line_kind = 'labor'", rs -> rs.getLong(1)));

            // part line 42: FK resolves through the parts mapping
            var l42 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT l.line_number, l.description, l.quantity,"
                    + " l.unit_price_override, p.part_number"
                    + " FROM canned_job_lines l"
                    + " LEFT JOIN parts p ON p.part_id = l.part_id"
                    + " WHERE l.canned_job_id ="
                    + " (SELECT canned_job_id FROM canned_jobs"
                    + " WHERE code = '55') AND l.line_number = 42",
                    rs -> new Object[] {rs.getInt(1), rs.getString(2),
                            rs.getBigDecimal(3), rs.getBigDecimal(4),
                            rs.getString(5)});
            assertEquals(42, (Integer) l42[0],
                    "the legacy LineNo carries over verbatim");
            assertEquals("FILTER,OIL", l42[1]);
            assertEquals(0, ((BigDecimal) l42[2]).compareTo(BigDecimal.ONE));
            assertEquals(0, ((BigDecimal) l42[3]).compareTo(m("17.08")),
                    "Price is the unit price override");
            assertEquals("1515", l42[4], "PartID resolves to the part");

            // part line 44: dangling PartID stays NULL (legacy
            // tolerated unresolved refs); line 45: null description
            // coalesces to ''.
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM canned_job_lines l"
                    + " WHERE l.part_id IS NULL AND l.line_kind = 'part'",
                    rs -> rs.getLong(1)),
                    "exactly the dangling part line");
            assertEquals("", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT description FROM canned_job_lines"
                    + " WHERE line_number = 45 AND line_kind = 'part'",
                    rs -> rs.getString(1)),
                    "null PartDescription coalesces to '' (NOT NULL)");

            // labor line 72: the LaborTypeID resolves through the
            // labor_codes mapping; EstTime is the line quantity
            // (copyToWorkOrder feeds it to addLabor's hours).
            var l72 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT l.quantity, l.unit_price_override,"
                    + " lc.code, l.description"
                    + " FROM canned_job_lines l"
                    + " LEFT JOIN labor_codes lc"
                    + " ON lc.labor_code_id = l.labor_code_id"
                    + " WHERE l.canned_job_id ="
                    + " (SELECT canned_job_id FROM canned_jobs"
                    + " WHERE code = '55') AND l.line_number = 72",
                    rs -> new Object[] {rs.getBigDecimal(1),
                            rs.getBigDecimal(2), rs.getString(3),
                            rs.getString(4)});
            assertEquals(0, ((BigDecimal) l72[0]).compareTo(m("0.5")),
                    "EstTime is the labor quantity");
            assertEquals(0, ((BigDecimal) l72[1]).compareTo(m("85.00")),
                    "LaborRate is the unit price override");
            assertEquals("100", l72[2], "LaborTypeID resolves");
            assertEquals("Lathe work", l72[3]);
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM canned_job_lines l"
                    + " WHERE l.labor_code_id IS NULL"
                    + " AND l.line_kind = 'labor'", rs -> rs.getLong(1)),
                    "exactly the dangling labor line");

            // ---- the legacy totals band reproduces: qty x override
            // (CannedJobsService.detail / frmCannedTotals) ----
            assertEquals(0, net.errs.engine.EngineDb.querySingle(c,
                    "SELECT SUM(l.quantity * l.unit_price_override)"
                    + " FROM canned_job_lines l WHERE l.canned_job_id ="
                    + " (SELECT canned_job_id FROM canned_jobs"
                    + " WHERE code = '55')",
                    rs -> rs.getBigDecimal(1))
                    .compareTo(m("17.08").add(m("25.58")).add(m("10.00"))
                            .add(m("1.00")).add(m("42.50"))
                            .add(m("50.00"))),
                    "the frmCannedTotals band = sum(qty x override)");
        }
    }
}
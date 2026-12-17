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
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Estimate import mapping proof: the Quick-Estimate family
 *  (tblQEstimate header + tblQEstimateCustomers customer/vehicle
 *  snapshot + tblQEParts/tblQELabor line tables — frmQEDetail,
 *  qryQEOpenTickets' Open Estimates tab) lands in estimates /
 *  estimate_lines. The header carries NO status column (verified
 *  against the research MDB + kb/03), so imported estimates land
 *  'draft' — the schema default and the status the All Open
 *  Tickets grid shows. Customer/vehicle resolve through the
 *  snapshot's SCustomerID/SVehicleID via the ref() pattern; an
 *  estimate whose customer does not resolve (the E125 JAMES KNIGHT
 *  walk-in shape) stays in source. 'Est' free-text lines land with
 *  NULL FKs; zero-quantity/zero-time lines stay in source
 *  (ck_est_line_qty); the F10 seen-set skips a repeated
 *  EstimateID. Runs the real importer (AutosExchange.importSnapshot)
 *  against a fresh portable store — the CLI path — like
 *  AutosImportCannedJobsTest. */
class AutosImportEstimatesTest {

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
    void estimatesAndLinesImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The three required tables may be empty; the parts and
            // labor-type fixtures give the line FKs something to
            // resolve against (snap20 shapes: customer 76 'UPS
            // Albany Gateway' + vehicle 1650 FMC COMMANDER 30 are
            // the E189 family, 1361 'City Of Albany' + 2809 Gillig
            // Bus the E181 family).
            var customers = table(db, "tblCustomers",
                    "CustomerID:LONG", "CompanyName");
            customers.addRowFromMap(row("CustomerID", 76L,
                    "CompanyName", "UPS Albany Gateway"));
            customers.addRowFromMap(row("CustomerID", 1361L,
                    "CompanyName", "City Of Albany"));
            var vehicles = table(db, "tblVehicles",
                    "Vehicle ID:LONG", "CustomerID:LONG", "Make",
                    "Model", "Year", "License");
            vehicles.addRowFromMap(row("Vehicle ID", 1650L,
                    "CustomerID", 76L, "Make", "FMC",
                    "Model", "COMMANDER 30", "Year", "1997",
                    "License", "496367"));
            vehicles.addRowFromMap(row("Vehicle ID", 2809L,
                    "CustomerID", 1361L, "Make", "Gillig",
                    "Model", "Bus", "Year", "2016",
                    "License", "16607"));
            table(db, "tblWorkorders", "WorkorderID",
                    "CustomerID:LONG", "Status");
            var parts = table(db, "tblParts", "PartID", "SKUNo",
                    "Comments", "TireSize", "PartDescription",
                    "Stock:BOOLEAN", "IsTire:BOOLEAN",
                    "PartTaxable:BOOLEAN", "GroupID",
                    "MinQuan:DOUBLE", "ReorderQuan:DOUBLE",
                    "HazWaste:DOUBLE", "FET:DOUBLE",
                    "CoreDep:DOUBLE", "VedorID:LONG",
                    "RetailPrice:MONEY", "RetailPriceB:MONEY",
                    "RetailPriceC:MONEY", "RetailPriceD:MONEY",
                    "OnHand:DOUBLE", "Location");
            parts.addRowFromMap(row("PartID", "1515", "SKUNo", "1515",
                    "PartDescription", "AIR BAGS"));
            parts.addRowFromMap(row("PartID", "3358", "SKUNo", "3358",
                    "PartDescription", "FUEL FILTER"));
            var types = table(db, "tblLaborTypes", "LaborTypeID",
                    "LaborTrackID", "Title", "Desciption",
                    "LaborRateA:MONEY", "LaborRateB:MONEY",
                    "LaborRateC:MONEY", "LaborRateD:MONEY",
                    "Taxable:BOOLEAN", "Hours:DOUBLE");
            types.addRowFromMap(row("LaborTypeID", "100", "Title",
                    "MACHINE/FAB WORK"));

            // Header fixture (the tblQEstimate column list, kb/03):
            // E189 (the UPS COMMANDER 30 shape, DateReceived on),
            // E181 (City Of Albany), E125 (the JAMES KNIGHT
            // walk-in — snapshot SCustomerID null, stays in source),
            // a repeated E189 (F10 seen-set skip — uq_estimate_number
            // would trip mid-transaction without the guard), and
            // E190 (dangling SCustomerID, stays in source).
            var header = table(db, "tblQEstimate", "EstimateID",
                    "ECustomerID:LONG", "DateReceived:SHORT_DATE_TIME",
                    "DateRequired:SHORT_DATE_TIME", "VehicleMilage:LONG",
                    "Problem", "NoWorkAmt:MONEY", "SalesTaxRate:DOUBLE",
                    "Type", "Search:LONG", "SalesTaxRate2:DOUBLE",
                    "LaborTaxRate1:DOUBLE", "LaborTaxRate2:DOUBLE");
            header.addRowFromMap(row("EstimateID", "E189",
                    "ECustomerID", 1L,
                    "DateReceived", LocalDateTime.of(2026, 7, 10, 0, 0),
                    "Problem", "COMMANDER 30 NO START", "Type",
                    "Estimate"));
            header.addRowFromMap(row("EstimateID", "E181",
                    "ECustomerID", 2L,
                    "DateReceived", LocalDateTime.of(2024, 7, 1, 0, 0),
                    "Problem", "BUS BRAKE CHECK", "Type", "Estimate"));
            header.addRowFromMap(row("EstimateID", "E125",
                    "ECustomerID", 3L,
                    "DateReceived", LocalDateTime.of(2005, 4, 15, 0, 0),
                    "Problem", "F-150 TUNE-UP", "Type", "Estimate"));
            header.addRowFromMap(row("EstimateID", "E189",
                    "ECustomerID", 5L, "Problem", "REPEAT", "Type",
                    "Estimate"));
            header.addRowFromMap(row("EstimateID", "E190",
                    "ECustomerID", 4L, "Problem", "DAN", "Type",
                    "Estimate"));

            // The customer/vehicle snapshot (one row per estimate,
            // keyed by ECustomerID): SCustomerID/SVehicleID are the
            // legacy form's own pointers into tblCustomers/tblVehicles.
            var snapshot = table(db, "tblQEstimateCustomers",
                    "ECustomerID:LONG", "CompanyName",
                    "ContactFirstName", "ContactLastName", "Make",
                    "Model", "Year", "License", "SCustomerID:LONG",
                    "SVehicleID:LONG");
            snapshot.addRowFromMap(row("ECustomerID", 1L,
                    "CompanyName", "UPS Albany Gateway", "Make", "FMC",
                    "Model", "COMMANDER 30", "Year", "1997",
                    "SCustomerID", 76L, "SVehicleID", 1650L));
            snapshot.addRowFromMap(row("ECustomerID", 2L,
                    "CompanyName", "City Of Albany", "Make", "Gillig",
                    "Model", "Bus", "Year", "2016", "SCustomerID",
                    1361L, "SVehicleID", 2809L));
            // The JAMES KNIGHT shape: the snapshot is the ONLY copy
            // of the customer (never filed under tblCustomers).
            snapshot.addRowFromMap(row("ECustomerID", 3L,
                    "ContactFirstName", "JAMES", "ContactLastName",
                    "KNIGHT", "Make", "Ford", "Model", "F-150",
                    "Year", "1998"));
            snapshot.addRowFromMap(row("ECustomerID", 4L,
                    "ContactFirstName", "DAN", "SCustomerID", 99999L));
            snapshot.addRowFromMap(row("ECustomerID", 5L,
                    "CompanyName", "UPS Albany Gateway", "SCustomerID",
                    76L, "SVehicleID", 1650L));

            // Part lines: a resolvable part, an 'Est' free-text line
            // (snap20: 49 of 135 — part_id stays NULL, description
            // carries), a zero-quantity row (ck_est_line_qty — stays
            // in source) and a line under the unresolved E125 header
            // (stays in source).
            var partLines = table(db, "tblQEParts",
                    "EstimatePartID:LONG", "EstimateID", "PartID",
                    "PartDescription", "Quantity:DOUBLE", "Price:MONEY",
                    "Cost:MONEY", "CoreDep:MONEY", "HazWasteCharge:MONEY",
                    "FET:MONEY", "PartTaxable:BOOLEAN",
                    "CoreTaxable:BOOLEAN", "GroupID", "VendorID",
                    "PartPONumber", "HazWasTaxable:BOOLEAN");
            partLines.addRowFromMap(row("EstimatePartID", 1L,
                    "EstimateID", "E189", "PartID", "1515",
                    "PartDescription", "AIR BAGS", "Quantity", 4.0,
                    "Price", m("200.00"), "PartTaxable", false));
            partLines.addRowFromMap(row("EstimatePartID", 2L,
                    "EstimateID", "E189", "PartID", "Est",
                    "PartDescription", "MISC FITTINGS", "Quantity",
                    10.0, "Price", m("2.50"), "PartTaxable", false));
            partLines.addRowFromMap(row("EstimatePartID", 3L,
                    "EstimateID", "E189", "PartID", "1515",
                    "PartDescription", "ZERO QTY", "Quantity", 0.0,
                    "Price", m("1.00")));
            partLines.addRowFromMap(row("EstimatePartID", 4L,
                    "EstimateID", "E125", "PartID", "3358",
                    "PartDescription", "UNDER UNRESOLVED", "Quantity",
                    1.0, "Price", m("5.00")));
            partLines.addRowFromMap(row("EstimatePartID", 5L,
                    "EstimateID", "E181", "PartID", "3358",
                    "PartDescription", "FUEL FILTER", "Quantity", 1.0,
                    "Price", m("25.58"), "PartTaxable", false));

            // Labor lines: a resolvable type, an 'Est' free-text
            // line (labor_code_id stays NULL), a zero-EstTime row
            // (stays in source) and the E181 line.
            var laborLines = table(db, "tblQELabor",
                    "EstimateLaborID:LONG", "EstimateID",
                    "LaborTypeID", "Description", "EstTime:DOUBLE",
                    "LaborType", "LaborRate:MONEY", "LaborTotal:MONEY",
                    "LaborTaxable:BOOLEAN");
            laborLines.addRowFromMap(row("EstimateLaborID", 1L,
                    "EstimateID", "E189", "LaborTypeID", "100",
                    "Description", "REPL. AIR BAGS", "EstTime", 6.0,
                    "LaborType", "A", "LaborRate", m("55.00"),
                    "LaborTotal", m("330.00"), "LaborTaxable", false));
            laborLines.addRowFromMap(row("EstimateLaborID", 2L,
                    "EstimateID", "E189", "LaborTypeID", "Est",
                    "Description", "SANDBLAST FRAME", "EstTime", 2.0,
                    "LaborType", "A", "LaborRate", m("60.00"),
                    "LaborTotal", m("120.00"), "LaborTaxable", false));
            laborLines.addRowFromMap(row("EstimateLaborID", 3L,
                    "EstimateID", "E189", "LaborTypeID", "100",
                    "Description", "ZERO TIME", "EstTime", 0.0,
                    "LaborRate", m("55.00")));
            laborLines.addRowFromMap(row("EstimateLaborID", 4L,
                    "EstimateID", "E181", "LaborTypeID", "100",
                    "Description", "BRAKE CHECK", "EstTime", 2.5,
                    "LaborRate", m("55.00"), "LaborTaxable", false));
        }

        // The CLI import path: initialize + migrations, then import
        // for the seeded shop 1 (the canned/labor-types test shape).
        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // ---- estimates: header mapping ----
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM estimates",
                    rs -> rs.getLong(1)),
                    "E125 (unresolved customer) and E190 (dangling "
                    + "SCustomerID) stay in source; the repeated E189 "
                    + "is skipped by the F10 seen-set");
            var e189 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT e.estimate_number, e.status, e.problem,"
                    + " e.created_at, c.company_name, a.model"
                    + " FROM estimates e"
                    + " JOIN customers c ON c.customer_id = e.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = e.asset_id"
                    + " WHERE e.estimate_number = 'E189'",
                    rs -> new Object[] {rs.getString(1),
                            rs.getString(2), rs.getString(3),
                            rs.getTimestamp(4), rs.getString(5),
                            rs.getString(6)});
            assertEquals("E189", e189[0],
                    "the legacy EstimateID carries over verbatim");
            assertEquals("draft", e189[1],
                    "legacy QE carries no status — the Open Estimates "
                    + "grid status is the import default");
            assertEquals("COMMANDER 30 NO START", e189[2]);
            assertEquals(LocalDateTime.of(2026, 7, 10, 0, 0),
                    ((java.sql.Timestamp) e189[3]).toLocalDateTime(),
                    "DateReceived carries to created_at (the grid's "
                    + "Received column)");
            assertEquals("UPS Albany Gateway", e189[4],
                    "SCustomerID resolves through the customers mapping");
            assertEquals("COMMANDER 30", e189[5],
                    "SVehicleID resolves through the assets mapping");
            var e181 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT c.company_name, a.model FROM estimates e"
                    + " JOIN customers c ON c.customer_id = e.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = e.asset_id"
                    + " WHERE e.estimate_number = 'E181'",
                    rs -> new Object[] {rs.getString(1),
                            rs.getString(2)});
            assertEquals("City Of Albany", e181[0]);
            assertEquals("Bus", e181[1]);
            assertNull(net.errs.engine.EngineDb.querySingle(c,
                    "SELECT estimate_id FROM estimates"
                    + " WHERE estimate_number = 'E125'",
                    rs -> rs.getLong(1)),
                    "the JAMES KNIGHT walk-in stays in source");

            // ---- the Open Estimates grid filter sees them ----
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM estimates"
                    + " WHERE shop_id = 1 AND status IN ('draft','sent')",
                    rs -> rs.getLong(1)),
                    "EstimateViewService.tickets parity");

            // ---- links: one per landed legacy header ----
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'estimate'"
                    + " AND external_table = 'tblQEstimate'",
                    rs -> rs.getLong(1)));

            // ---- estimate_lines: the legacy line-kind split ----
            assertEquals(6L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM estimate_lines",
                    rs -> rs.getLong(1)),
                    "zero-qty/zero-time lines and the unresolved"
                    + " header's line stay in source");
            assertEquals(4L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM estimate_lines l JOIN"
                    + " estimates e ON e.estimate_id = l.estimate_id"
                    + " WHERE e.estimate_number = 'E189'",
                    rs -> rs.getLong(1)));

            // E189 lines: part line 1 FK resolves and the sequence is
            // numbered from 1 (legacy carries no line numbers — parts
            // land first, then labor).
            var lines = net.errs.engine.EngineDb.queryList(c,
                    "SELECT l.line_number, l.line_kind,"
                    + " l.description, l.quantity, l.unit_price,"
                    + " l.taxable, COALESCE(p.part_number, ''),"
                    + " COALESCE(lc.code, '')"
                    + " FROM estimate_lines l"
                    + " LEFT JOIN parts p ON p.part_id = l.part_id"
                    + " LEFT JOIN labor_codes lc"
                    + " ON lc.labor_code_id = l.labor_code_id"
                    + " WHERE l.estimate_id = (SELECT estimate_id FROM"
                    + " estimates WHERE estimate_number = 'E189')"
                    + " ORDER BY l.line_number",
                    rs -> new Object[] {rs.getInt(1), rs.getString(2),
                            rs.getString(3), rs.getBigDecimal(4),
                            rs.getBigDecimal(5), rs.getBoolean(6),
                            rs.getString(7), rs.getString(8)});
            assertEquals(4, lines.size());
            assertEquals(1, ((Number) lines.get(0)[0]).intValue());
            assertEquals("part", lines.get(0)[1]);
            assertEquals("AIR BAGS", lines.get(0)[2]);
            assertEquals(0, ((BigDecimal) lines.get(0)[3])
                    .compareTo(BigDecimal.valueOf(4)));
            assertEquals(0, ((BigDecimal) lines.get(0)[4])
                    .compareTo(m("200.00")));
            assertEquals(false, lines.get(0)[5],
                    "PartTaxable carries over");
            assertEquals("1515", lines.get(0)[6],
                    "PartID resolves to the part");
            assertEquals(2, ((Number) lines.get(1)[0]).intValue());
            assertEquals("part", lines.get(1)[1]);
            assertEquals("MISC FITTINGS", lines.get(1)[2]);
            assertEquals("", lines.get(1)[6],
                    "the 'Est' free-text part line keeps its "
                    + "description with a NULL part FK");
            assertEquals(3, ((Number) lines.get(2)[0]).intValue());
            assertEquals("labor", lines.get(2)[1]);
            assertEquals("REPL. AIR BAGS", lines.get(2)[2]);
            assertEquals("100", lines.get(2)[7],
                    "LaborTypeID resolves to the labor code");
            assertEquals(0, ((BigDecimal) lines.get(2)[4])
                    .compareTo(m("55.00")),
                    "LaborRate is the unit price");
            assertEquals(4, ((Number) lines.get(3)[0]).intValue());
            assertEquals("labor", lines.get(3)[1]);
            assertEquals("", lines.get(3)[7],
                    "the 'Est' free-text labor line keeps its "
                    + "description with a NULL labor FK");

            // ---- the legacy totals band reproduces: qty x price ----
            assertEquals(0, net.errs.engine.EngineDb.querySingle(c,
                    "SELECT SUM(l.quantity * l.unit_price)"
                    + " FROM estimate_lines l WHERE l.estimate_id ="
                    + " (SELECT estimate_id FROM estimates"
                    + " WHERE estimate_number = 'E189')",
                    rs -> rs.getBigDecimal(1))
                    .compareTo(m("800.00").add(m("25.00"))
                            .add(m("330.00")).add(m("120.00"))),
                    "the qryQETotals band = sum(qty x price)");
            assertNotNull(net.errs.engine.EngineDb.querySingle(c,
                    "SELECT created_at FROM estimates"
                    + " WHERE estimate_number = 'E181'",
                    rs -> rs.getTimestamp(1)),
                    "E181 DateReceived carries");
            assertTrue(true);
        }
    }
}

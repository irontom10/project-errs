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
import net.errs.portable.AutosImport.HrsRoute;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** fx-wo-complaint-hrs-routing: the legacy shop typed machine-hour
 *  readings into the tblWorkorders Problem memo (capture
 *  vm/shots/wo-vehicle-problems-hrs.png — WO 18386 'HRS:4443.33';
 *  kb/03-db-schema-raw.sql tblWorkorders carries no hours column,
 *  only VehicleMilage/VehicleMilageOut). A bare HRS reading routes to
 *  work_orders.engine_hours_in at import; every other memo passes
 *  through untouched. Parser unit proofs first, then the re-import
 *  fixture proof through the real CLI path (AutosExchange.
 *  importSnapshot) like AutosImportCannedJobsTest. */
class AutosImportComplaintHrsTest {

    @TempDir
    Path dir;

    // ---- parser unit proofs (the four live variants + passthrough) ----

    @Test
    void bareHrsReadingsRouteToEngineHours() {
        // the four variants the carryover MDB carries (case, inner
        // space, decimal spread): HRS:1552, hrs: 4045, hrs: 1133,
        // HRS:4443.33 (WO 18386 — the capture's work order).
        assertRouted("HRS:1552", "1552");
        assertRouted("hrs: 4045", "4045");
        assertRouted("hrs: 1133", "1133");
        assertRouted("HRS:4443.33", "4443.33");
        // the other live colon shapes: no inner space, spaced colon.
        assertRouted("HRS:5629", "5629");
        assertRouted("HRS: 12819", "12819");
    }

    @Test
    void nonMatchingMemosPassThroughUnchanged() {
        // the live near-misses: no colon, period separator, equals
        // separator, reading-suffix and spelled-out shapes stay in the
        // complaint verbatim (the parser routes bare readings only).
        for (String memo : new String[] {
                "hrs 2120", "HRS 3330", "3386 HRS", "HRS. 10257",
                "HRS=893", "HOURS: 3742", "UPS#5112 HRS- 6663",
                "HRS670 MILES 10619", "3600 HRS.",
                "rear cab is not working\nHRS 1532"}) {
            HrsRoute r = AutosImport.routeHrs(memo);
            assertNull(r.hours(), "not a bare reading: " + memo);
            assertEquals(memo, r.complaint(), "complaint unchanged: " + memo);
        }
        // empty and NULL complaints pass through unchanged (the proper
        // empty state stays empty — nothing is invented).
        HrsRoute empty = AutosImport.routeHrs("");
        assertNull(empty.hours());
        assertEquals("", empty.complaint());
        HrsRoute nil = AutosImport.routeHrs(null);
        assertNull(nil.hours());
        assertNull(nil.complaint());
    }

    private static void assertRouted(String memo, String hours) {
        HrsRoute r = AutosImport.routeHrs(memo);
        assertTrue(r.hours() != null, "bare reading routes: " + memo);
        assertEquals(0, r.hours().compareTo(new BigDecimal(hours)),
                "reading " + memo + " -> " + hours);
        assertNull(r.complaint(),
                "the bare memo leaves an empty complaint: " + memo);
    }

    // ---- re-import fixture proof (the CLI path) ----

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

    @Test
    void hrsRowsLandOnEngineHoursInWithTheComplaintRouted() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblCustomers", "CustomerID", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            var wos = table(db, "tblWorkorders", "WorkorderID",
                    "CustomerID", "Status", "Problem");
            var cust = db.getTable("tblCustomers");
            cust.addRowFromMap(row("CustomerID", "1",
                    "CompanyName", "HRS ROUTING SHOP"));
            // the four live variants plus the two passthrough shapes
            // and the NULL-memo empty state.
            wos.addRowFromMap(row("WorkorderID", "18386", "CustomerID",
                    "1", "Status", "Completed", "Problem", "HRS:4443.33"));
            wos.addRowFromMap(row("WorkorderID", "12813", "CustomerID",
                    "1", "Status", "Completed", "Problem", "HRS:1552"));
            wos.addRowFromMap(row("WorkorderID", "17914", "CustomerID",
                    "1", "Status", "Completed", "Problem", "hrs: 4045"));
            wos.addRowFromMap(row("WorkorderID", "17916", "CustomerID",
                    "1", "Status", "Completed", "Problem", "hrs: 1133"));
            wos.addRowFromMap(row("WorkorderID", "7546", "CustomerID",
                    "1", "Status", "Completed", "Problem", "HRS 3330"));
            wos.addRowFromMap(row("WorkorderID", "7291", "CustomerID",
                    "1", "Status", "Completed", "Problem", (Object) null));
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            assertEquals(6L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM work_orders",
                    rs -> rs.getLong(1)));
            // the capture's work order: reading routed, complaint empty.
            var wo = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT complaint, engine_hours_in, engine_hours_out"
                    + " FROM work_orders WHERE work_order_number = '18386'",
                    rs -> new Object[] {rs.getString(1), rs.getObject(2),
                            rs.getObject(3)});
            assertNull(wo[0], "the bare memo leaves the complaint empty");
            assertEquals(0, ((BigDecimal) wo[1]).compareTo(
                    new BigDecimal("4443.33")),
                    "HRS:4443.33 lands on engine_hours_in");
            assertNull(wo[2], "no out reading is invented");
            for (String[] probe : new String[][] {
                    {"12813", "1552"}, {"17914", "4045"},
                    {"17916", "1133"}}) {
                var r = net.errs.engine.EngineDb.querySingle(c,
                        "SELECT complaint, engine_hours_in FROM work_orders"
                        + " WHERE work_order_number = ?",
                        rs -> new Object[] {rs.getString(1),
                                rs.getObject(2)}, probe[0]);
                assertNull(r[0], "bare memo " + probe[0] + " routes away");
                assertEquals(0, ((BigDecimal) r[1]).compareTo(
                        new BigDecimal(probe[1])), probe[0] + " hours");
            }
            // passthrough: non-bare memo and NULL memo untouched.
            var pass = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT complaint, engine_hours_in FROM work_orders"
                    + " WHERE work_order_number = '7546'",
                    rs -> new Object[] {rs.getString(1), rs.getObject(2)});
            assertEquals("HRS 3330", pass[0], "non-bare memo unchanged");
            assertNull(pass[1], "non-bare memo routes nothing");
            var nil = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT complaint, engine_hours_in FROM work_orders"
                    + " WHERE work_order_number = '7291'",
                    rs -> new Object[] {rs.getString(1), rs.getObject(2)});
            assertNull(nil[0], "NULL memo stays NULL");
            assertNull(nil[1], "NULL memo routes nothing");
        }
    }
}
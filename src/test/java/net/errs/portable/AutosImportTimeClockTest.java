package net.errs.portable;

import com.healthmarketscience.jackcess.ColumnBuilder;
import com.healthmarketscience.jackcess.DataType;
import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.Table;
import com.healthmarketscience.jackcess.TableBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** fx-import-timeclock-payroll import proof: the legacy time-clock
 *  family lands in time_entries through the real importer
 *  (AutosExchange.importSnapshot) against a fresh portable store.
 *  Fixture shape mirrors the research-census dispositions: the
 *  time-only cells on the Jet epoch (1899-12-30) with the real day on
 *  TransDate (00:00), the open punch (null ClockOut, TransTypeID=1),
 *  the unmatched free-text employee code (SHANE — every legacy punch
 *  query INNER JOINs tblEmployees, so legacy hid these rows too), the
 *  inverted interval (ck_time_entry_order keeps it in source), the
 *  null-TransDate row (research LineNo 166), the exact-duplicate
 *  interval (research LineNo 2/5 — no unique key, both land), the
 *  WO-linked labor punch (WOLaborID resolves), the standalone punch
 *  (WOLaborID 0), the dangling WOLaborID (deleted line), the
 *  null-StartTime and the all-null junk shapes (research: 9 rows),
 *  plus the display-only tblEmpTransType enum that lands nowhere. */
class AutosImportTimeClockTest {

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

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2)
            m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static Timestamp t(String v) {
        return Timestamp.valueOf(v);
    }

    /** An employee row (the importer's employees case reads the full
     *  0024 column set; jackcess tolerates absent columns as null,
     *  the fixture carries the real shape anyway). */
    private static Map<String, Object> emp(String id) {
        return row("EmployeeId", id, "PayTypeID", 16L, "Supervisor", null,
                "SearchKey", null, "Firstname", id, "Middlename", null,
                "Lastname", id, "Addr1", null, "Addr2", null, "City", null,
                "State", null, "country", null, "Zip", null, "SSNNo", null,
                "OfficePhone", null, "Officephone/fax", null,
                "Officephone/data", null, "HomePhone", null, "SexMale",
                true, "BirthDate", null, "HireDate", null,
                "TerminationDate", null, "LastReview", null,
                "NextReview", null, "EmergNotify", null, "Pay", null,
                "EEOClass", 0, "CurrentStatus", null, "Comments", null,
                "Active", true);
    }

    @Test
    void timeClockAndWoPunchesImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            // The required masters may be empty; this fixture lands one
            // customer + WO + labor line so the WO punch resolves.
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName")
                    .addRow(43, "Alpha");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status").addRow("17950", 43, "Completed");
            table(db, "tblEmployees",
                    "EmployeeId", "PayTypeID:LONG", "Supervisor",
                    "SearchKey", "Firstname", "Middlename", "Lastname",
                    "Addr1", "Addr2", "City", "State", "country", "Zip",
                    "SSNNo", "OfficePhone", "Officephone/fax",
                    "Officephone/data", "HomePhone", "SexMale:BOOLEAN",
                    "BirthDate:SHORT_DATE_TIME",
                    "HireDate:SHORT_DATE_TIME",
                    "TerminationDate:SHORT_DATE_TIME",
                    "LastReview:SHORT_DATE_TIME",
                    "NextReview:SHORT_DATE_TIME", "EmergNotify",
                    "Pay:MONEY", "EEOClass:INT", "CurrentStatus",
                    "Comments", "Active:BOOLEAN");
            var employees = db.getTable("tblEmployees");
            employees.addRowFromMap(emp("E1"));
            employees.addRowFromMap(emp("E4"));
            employees.addRowFromMap(emp("E8"));

            // The WO labor line the WOLaborID punch resolves through.
            table(db, "tblWOLabor",
                    "LaborID:LONG", "WorkOrderID", "LaborTypeID",
                    "EmployeeID", "Description", "LaborRate:MONEY",
                    "LaborTaxable:BOOLEAN", "LWarranty:BOOLEAN",
                    "LComp:BOOLEAN", "LCompDate:SHORT_DATE_TIME",
                    "ActualTime:DOUBLE", "EstTime:DOUBLE");
            db.getTable("tblWOLabor").addRowFromMap(row(
                    "LaborID", 45L, "WorkOrderID", "17950", "LaborTypeID",
                    null, "EmployeeID", "E1", "Description", "Engine work",
                    "LaborRate", null, "LaborTaxable", false, "LWarranty",
                    false, "LComp", false, "LCompDate", null,
                    "ActualTime", null, "EstTime", null));

            // tblEmpTimeClock: the shop clock (frmEmpClockInOut). The
            // four cells are time-only on the Jet epoch; TransDate
            // carries the day at 00:00.
            table(db, "tblEmpTimeClock",
                    "LineNo:LONG", "EmployeeID",
                    "TransDate:SHORT_DATE_TIME",
                    "Clockin:SHORT_DATE_TIME",
                    "ClockOut:SHORT_DATE_TIME", "TransTypeID:LONG");
            var clock = db.getTable("tblEmpTimeClock");
            // L1: the full interval — lands 08:00 -> 16:30.
            clock.addRowFromMap(row("LineNo", 1L, "EmployeeID", "E1",
                    "TransDate", t("2005-07-01 00:00:00"),
                    "Clockin", t("1899-12-30 08:00:00"),
                    "ClockOut", t("1899-12-30 16:30:00"),
                    "TransTypeID", 2L));
            // L2: the open punch (TransTypeID=1, ClockOut null) — lands
            // with ended_at NULL (the legacy IsNull(Clockout) shape).
            clock.addRowFromMap(row("LineNo", 2L, "EmployeeID", "E1",
                    "TransDate", t("2005-07-02 00:00:00"),
                    "Clockin", t("1899-12-30 09:15:00"),
                    "ClockOut", null, "TransTypeID", 1L));
            // L3: the unmatched free-text code — stays in source (the
            // research census's SHANE; legacy's INNER JOIN hid it).
            clock.addRowFromMap(row("LineNo", 3L, "EmployeeID", "SHANE",
                    "TransDate", t("2005-07-03 00:00:00"),
                    "Clockin", t("1899-12-30 08:00:00"),
                    "ClockOut", t("1899-12-30 12:00:00"),
                    "TransTypeID", 2L));
            // L4: ClockOut before Clockin (research LineNo 8/20 shape)
            // — ck_time_entry_order keeps it in source.
            clock.addRowFromMap(row("LineNo", 4L, "EmployeeID", "E8",
                    "TransDate", t("2005-07-04 00:00:00"),
                    "Clockin", t("1899-12-30 23:30:00"),
                    "ClockOut", t("1899-12-30 22:00:00"),
                    "TransTypeID", 2L));
            // L5: null TransDate (research LineNo 166) — the day is
            // unrecoverable, stays in source.
            clock.addRowFromMap(row("LineNo", 5L, "EmployeeID", "E4",
                    "TransDate", null,
                    "Clockin", t("1899-12-30 21:14:05"),
                    "ClockOut", t("1899-12-30 21:14:13"),
                    "TransTypeID", 2L));
            // L6: a cell that already carries a real day wins verbatim
            // (defensive shape; both corpora are all-epoch).
            clock.addRowFromMap(row("LineNo", 6L, "EmployeeID", "E4",
                    "TransDate", t("2005-07-06 00:00:00"),
                    "Clockin", t("2005-07-06 07:00:00"),
                    "ClockOut", t("2005-07-06 15:00:00"),
                    "TransTypeID", 2L));
            // L7: the exact duplicate interval (research LineNo 2/5
            // shape) — time_entries carries no unique key, both land
            // as legacy's non-DISTINCT queries showed both.
            clock.addRowFromMap(row("LineNo", 7L, "EmployeeID", "E1",
                    "TransDate", t("2005-07-01 00:00:00"),
                    "Clockin", t("1899-12-30 08:00:00"),
                    "ClockOut", t("1899-12-30 16:30:00"),
                    "TransTypeID", 2L));

            // tblWOLaborEmpTime: the per-WO labor punches
            // (frmEmpClockInOutWO, lookup by WOLaborID+EmployeeID).
            table(db, "tblWOLaborEmpTime",
                    "LineNo:LONG", "WOLaborID:LONG", "EmployeeID",
                    "TransDate:SHORT_DATE_TIME",
                    "StartTime:SHORT_DATE_TIME",
                    "StopTime:SHORT_DATE_TIME", "ClkHrs:DOUBLE", "Notes");
            var wo = db.getTable("tblWOLaborEmpTime");
            // L10: WOLaborID 45 resolves — lands 'labor' with the line
            // and its work order.
            wo.addRowFromMap(row("LineNo", 10L, "WOLaborID", 45L,
                    "EmployeeID", "E1",
                    "TransDate", t("2005-07-01 00:00:00"),
                    "StartTime", t("1899-12-30 08:00:00"),
                    "StopTime", t("1899-12-30 12:30:00"),
                    "ClkHrs", 4.5, "Notes", null));
            // L11: WOLaborID 0 — the standalone shop punch (research:
            // 125 rows), lands 'shift' unlinked; Notes carries.
            wo.addRowFromMap(row("LineNo", 11L, "WOLaborID", 0L,
                    "EmployeeID", "E1",
                    "TransDate", t("2005-07-02 00:00:00"),
                    "StartTime", t("1899-12-30 13:00:00"),
                    "StopTime", t("1899-12-30 14:00:00"),
                    "ClkHrs", 1.0, "Notes", "PTO AND PARTS"));
            // L12: dangling WOLaborID (the deleted-line shape; research
            // census: 58 rows) — lands 'shift' unlinked.
            wo.addRowFromMap(row("LineNo", 12L, "WOLaborID", 999L,
                    "EmployeeID", "E1",
                    "TransDate", t("2005-07-03 00:00:00"),
                    "StartTime", t("1899-12-30 09:00:00"),
                    "StopTime", t("1899-12-30 10:00:00"),
                    "ClkHrs", 1.0, "Notes", null));
            // L13: unmatched code (GMG) — stays in source.
            wo.addRowFromMap(row("LineNo", 13L, "WOLaborID", 0L,
                    "EmployeeID", "GMG",
                    "TransDate", t("2005-07-04 00:00:00"),
                    "StartTime", t("1899-12-30 08:00:00"),
                    "StopTime", t("1899-12-30 16:00:00"),
                    "ClkHrs", 8.0, "Notes", null));
            // L14: null TransDate with an epoch StartTime — the day is
            // unrecoverable, stays in source.
            wo.addRowFromMap(row("LineNo", 14L, "WOLaborID", 0L,
                    "EmployeeID", "E1",
                    "TransDate", null,
                    "StartTime", t("1899-12-30 08:00:00"),
                    "StopTime", null, "ClkHrs", null, "Notes", null));
            // L15: null StartTime — started_at NOT NULL, stays in
            // source (research: 58 rows).
            wo.addRowFromMap(row("LineNo", 15L, "WOLaborID", 0L,
                    "EmployeeID", "E1",
                    "TransDate", t("2005-07-05 00:00:00"),
                    "StartTime", null,
                    "StopTime", t("1899-12-30 17:00:00"),
                    "ClkHrs", null, "Notes", null));
            // L16: the all-null junk shape (research: 9 rows of
            // WOLaborID=0/E1/nothing) — stays in source.
            wo.addRowFromMap(row("LineNo", 16L, "WOLaborID", 0L,
                    "EmployeeID", "E1",
                    "TransDate", null, "StartTime", null, "StopTime", null,
                    "ClkHrs", null, "Notes", null));

            // tblEmpTransType: the fixed 6-row legacy enum — display-only
            // (the reports join it for the TransType text); entry_kind
            // covers the semantics, so it lands in no ERRS table.
            table(db, "tblEmpTransType", "TransTypeID:LONG", "TransType");
            var types = db.getTable("tblEmpTransType");
            types.addRowFromMap(row("TransTypeID", 1L, "TransType", "Clock In"));
            types.addRowFromMap(row("TransTypeID", 2L, "TransType", "Clock Out"));
            types.addRowFromMap(row("TransTypeID", 3L, "TransType", "Clock In Lunch"));
            types.addRowFromMap(row("TransTypeID", 4L, "TransType", "Clock Out Lunch"));
            types.addRowFromMap(row("TransTypeID", 5L, "TransType", "Clock In Break"));
            types.addRowFromMap(row("TransTypeID", 6L, "TransType", "Clock Out Break"));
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
            // 4 clock rows (L1/L2/L6/L7) + 3 WO rows (L10/L11/L12)
            // land; the seven stay-in-source shapes never do.
            assertEquals(7L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM time_entries",
                    rs -> rs.getLong(1)));
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM time_entries"
                    + " WHERE started_at < '1900-01-01'",
                    rs -> rs.getLong(1)),
                    "no epoch-day garbage ever lands");

            var rows = net.errs.engine.EngineDb.queryList(c,
                    "SELECT e.employee_code, t.entry_kind, t.started_at,"
                    + " t.ended_at, t.notes, w.work_order_number,"
                    + " (t.work_order_labor_id IS NOT NULL) AS linked"
                    + " FROM time_entries t"
                    + " JOIN employees e ON e.employee_id = t.employee_id"
                    + " LEFT JOIN work_orders w ON w.work_order_id ="
                    + " t.work_order_id"
                    + " ORDER BY t.started_at, t.time_entry_id",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getTimestamp(3), rs.getTimestamp(4),
                            rs.getString(5), rs.getString(6),
                            rs.getBoolean(7)});
            assertEquals(7, rows.size());
            // TC L1: the full shop-clock interval, 'shift' (the
            // EmployeesService.punch() session-row kind), no WO link.
            assertEquals("E1", rows.get(0)[0]);
            assertEquals("shift", rows.get(0)[1]);
            assertEquals(t("2005-07-01 08:00:00"), rows.get(0)[2]);
            assertEquals(t("2005-07-01 16:30:00"), rows.get(0)[3]);
            assertNull(rows.get(0)[4]);
            assertNull(rows.get(0)[5]);
            assertEquals(false, rows.get(0)[6]);
            // TC L7: the duplicate interval lands both (no unique key;
            // legacy's queries were not DISTINCT).
            assertEquals("shift", rows.get(1)[1]);
            assertEquals(t("2005-07-01 16:30:00"), rows.get(1)[3]);
            // WE L10: the WO-linked punch — 'labor' with the line and
            // its work order (EmpPunchesReport/WorkForDayReport read
            // through work_order_id).
            assertEquals("E1", rows.get(2)[0]);
            assertEquals("labor", rows.get(2)[1]);
            assertEquals(t("2005-07-01 08:00:00"), rows.get(2)[2]);
            assertEquals(t("2005-07-01 12:30:00"), rows.get(2)[3]);
            assertEquals("17950", rows.get(2)[5]);
            assertEquals(true, rows.get(2)[6]);
            // TC L2: the open punch keeps ended_at NULL.
            assertEquals(t("2005-07-02 09:15:00"), rows.get(3)[2]);
            assertNull(rows.get(3)[3], "the open punch keeps ended_at NULL");
            // WE L11: the standalone punch with its Notes.
            assertEquals("shift", rows.get(4)[1]);
            assertEquals(t("2005-07-02 13:00:00"), rows.get(4)[2]);
            assertEquals("PTO AND PARTS", rows.get(4)[4]);
            assertNull(rows.get(4)[5], "WOLaborID 0 carries no WO");
            assertEquals(false, rows.get(4)[6]);
            // WE L12: the dangling WOLaborID lands unlinked.
            assertEquals("shift", rows.get(5)[1]);
            assertEquals(t("2005-07-03 09:00:00"), rows.get(5)[2]);
            assertNull(rows.get(5)[5]);
            assertEquals(false, rows.get(5)[6]);
            // TC L6: a cell carrying a real day wins verbatim.
            assertEquals("E4", rows.get(6)[0]);
            assertEquals(t("2005-07-06 07:00:00"), rows.get(6)[2]);
            assertEquals(t("2005-07-06 15:00:00"), rows.get(6)[3]);

            // The 'labor' link is consistent: the line and the entry
            // agree on the work order.
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM time_entries t"
                    + " JOIN work_order_labor wl ON wl.work_order_labor_id ="
                    + " t.work_order_labor_id"
                    + " WHERE wl.work_order_id = t.work_order_id",
                    rs -> rs.getLong(1)));
        }
    }
}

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Maintenance import mapping proof: tblReminders lands in
 *  maintenance_plans (blank ReminderName and a plan without a
 *  positive DefaultDays/DefaultMiles interval stay in source —
 *  ck_maintenance_has_interval) and tblRemindersSet lands in
 *  maintenance_reminders (orphan plan/vehicle stay in source, a
 *  deref customer stays NULL, DateFinished/DateDue carry their DATE
 *  part, a negative Mileage stays unset, DateSent lands as the
 *  notification timestamp and the legacy Sent flag derives the
 *  status done/active). Runs the real importer
 *  (AutosExchange.importSnapshot) against a fresh portable store —
 *  the CLI path — like AutosImportCannedJobsTest. */
class AutosImportMaintenanceTest {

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

    private static Timestamp ts(String v) {
        return Timestamp.valueOf(v);
    }

    @Test
    void maintenancePlansAndRemindersImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            var customers = table(db, "tblCustomers", "CustomerID:LONG",
                    "CompanyName");
            customers.addRowFromMap(row("CustomerID", 1L,
                    "CompanyName", "MAINT CO"));
            var vehicles = table(db, "tblVehicles", "Vehicle ID:LONG",
                    "CustomerID:LONG");
            vehicles.addRowFromMap(row("Vehicle ID", 100L,
                    "CustomerID", 1L));
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // Plans: a days-interval, a miles-interval, a
            // zero-zero row (ck_maintenance_has_interval — stays in
            // source) and a blank-name row (NOT NULL — stays).
            var plans = table(db, "tblReminders", "ReminderID:LONG",
                    "ReminderName", "DefaultDays:LONG",
                    "DefaultMiles:LONG");
            plans.addRowFromMap(row("ReminderID", 1L,
                    "ReminderName", "OIL CHANGE",
                    "DefaultDays", 90L, "DefaultMiles", 0L));
            plans.addRowFromMap(row("ReminderID", 2L,
                    "ReminderName", "CHASSIS LUBE",
                    "DefaultDays", 0L, "DefaultMiles", 3000L));
            plans.addRowFromMap(row("ReminderID", 3L,
                    "ReminderName", "NO INTERVAL",
                    "DefaultDays", 0L, "DefaultMiles", 0L));
            plans.addRowFromMap(row("ReminderID", 4L,
                    "ReminderName", "", "DefaultDays", 30L));
            // Reminders: an active row with a full service history,
            // a done row (Sent flag), an orphan plan (R99), an
            // orphan vehicle (999), a deref customer (999) with a
            // negative mileage and null datetimes, and a null
            // mileage row.
            var rems = table(db, "tblRemindersSet", "LineNo:LONG",
                    "ReminderID:LONG", "CustomerID:LONG",
                    "VehicleID:LONG", "DateFinished:SHORT_DATE_TIME",
                    "DateDue:SHORT_DATE_TIME", "Mileage:LONG",
                    "Sent:BOOLEAN", "DateSent:SHORT_DATE_TIME");
            rems.addRowFromMap(row("LineNo", 1L, "ReminderID", 1L,
                    "CustomerID", 1L, "VehicleID", 100L,
                    "DateFinished", ts("2002-10-01 10:00:00"),
                    "DateDue", ts("2003-01-01 00:00:00"),
                    "Mileage", 5000L, "Sent", false,
                    "DateSent", ts("2002-12-01 09:00:00")));
            rems.addRowFromMap(row("LineNo", 2L, "ReminderID", 1L,
                    "CustomerID", 1L, "VehicleID", 100L,
                    "DateDue", ts("2003-06-01 00:00:00"),
                    "Mileage", 7777L, "Sent", true));
            rems.addRowFromMap(row("LineNo", 3L, "ReminderID", 99L,
                    "CustomerID", 1L, "VehicleID", 100L,
                    "Mileage", 1L, "Sent", false));
            rems.addRowFromMap(row("LineNo", 4L, "ReminderID", 2L,
                    "CustomerID", 1L, "VehicleID", 999L,
                    "Mileage", 1L, "Sent", false));
            rems.addRowFromMap(row("LineNo", 5L, "ReminderID", 2L,
                    "CustomerID", 999L, "VehicleID", 100L,
                    "Mileage", -5L, "Sent", false));
            rems.addRowFromMap(row("LineNo", 6L, "ReminderID", 2L,
                    "CustomerID", 1L, "VehicleID", 100L,
                    "Mileage", null, "Sent", false));
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // ---- plans: the zero-interval and blank-name rows
            // stay in source ----
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM maintenance_plans",
                    rs -> rs.getLong(1)));
            var oil = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT name, interval_days, interval_miles, active"
                    + " FROM maintenance_plans WHERE name = 'OIL CHANGE'",
                    rs -> new Object[] {rs.getString(1),
                            rs.getObject(2), rs.getObject(3),
                            rs.getBoolean(4)});
            assertEquals(90, ((Number) oil[1]).intValue());
            assertNull(oil[2], "DefaultMiles 0 = no miles interval");
            assertTrue((Boolean) oil[3], "imported plans are active");
            var lube = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT interval_days, interval_miles"
                    + " FROM maintenance_plans WHERE name ="
                    + " 'CHASSIS LUBE'",
                    rs -> new Object[] {rs.getObject(1), rs.getObject(2)});
            assertNull(lube[0], "DefaultDays 0 = no days interval");
            assertEquals(3000, ((Number) lube[1]).intValue());

            // ---- reminders: 4 of 6 land (orphan plan, orphan
            // vehicle stay in source) ----
            assertEquals(4L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM maintenance_reminders",
                    rs -> rs.getLong(1)));
            // the done row: Sent derives status done, DateFinished
            // null stays null, DateDue carries its DATE part.
            var done = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT last_service_at, next_due_on,"
                    + " next_due_mileage, last_notified_at"
                    + " FROM maintenance_reminders WHERE status = 'done'",
                    rs -> new Object[] {rs.getObject(1),
                            rs.getObject(2), rs.getObject(3),
                            rs.getObject(4)});
            assertNull(done[0], "null DateFinished stays null");
            assertEquals(java.sql.Date.valueOf("2003-06-01"), done[1],
                    "DateDue carries its DATE part");
            assertEquals(7777L, ((Number) done[2]).longValue());
            assertNull(done[3], "null DateSent stays null");
            // the active row with a full history: the DATE part of
            // DateFinished and the notification timestamp.
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM maintenance_reminders"
                    + " WHERE status = 'active'"
                    + " AND last_service_at = DATE '2002-10-01'",
                    rs -> rs.getLong(1)));
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM maintenance_reminders"
                    + " WHERE last_notified_at ="
                    + " TIMESTAMP '2002-12-01 09:00:00'",
                    rs -> rs.getLong(1)));
            // the deref row: unknown customer stays NULL and the
            // negative mileage stays unset — exactly one row.
            assertEquals(1L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM maintenance_reminders"
                    + " WHERE customer_id IS NULL"
                    + " AND next_due_mileage IS NULL",
                    rs -> rs.getLong(1)));
            // no external_record_links entries (the maintenance
            // lane writes none).
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE external_table IN ('tblReminders',"
                    + " 'tblRemindersSet')",
                    rs -> rs.getLong(1)));
        }
    }
}
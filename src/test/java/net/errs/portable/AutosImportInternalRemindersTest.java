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

/** Employee-notes import mapping proof: tblInternalReminders lands
 *  in internal_reminders through the generic mapping (ReminderService
 *  documents the legacy target): emp_id carries the legacy free-form
 *  employee code text, the notes carry over verbatim (multi-line
 *  MEMO), null EmpID stays NULL and the IRDate/IRTime datetime cells
 *  land as timestamps (jackcess LocalDateTime). Every row is
 *  shop-scoped and traced through external_record_links (the generic
 *  loop rule). Runs the real importer (AutosExchange.importSnapshot)
 *  against a fresh portable store — the CLI path — like
 *  AutosImportCannedJobsTest. */
class AutosImportInternalRemindersTest {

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

    @Test
    void employeeNotesImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // snap20 shapes (ReminderID/EmpID/IRNotes/IRDate/IRTime):
            // a full row with employee code and both datetimes, a
            // null-EmpID multi-line MEMO row and a null-datetime row.
            var notes = table(db, "tblInternalReminders",
                    "ReminderID:LONG", "EmpID", "IRNotes",
                    "IRDate:SHORT_DATE_TIME", "IRTime:SHORT_DATE_TIME");
            notes.addRowFromMap(row("ReminderID", 7L, "EmpID", "E1",
                    "IRNotes", "QUEST AIR TANK",
                    "IRDate", Timestamp.valueOf("2001-03-15 08:30:00"),
                    "IRTime", Timestamp.valueOf("2001-03-15 08:30:00")));
            notes.addRowFromMap(row("ReminderID", 8L,
                    "IRNotes", "BIG COMP. 1500.00\nSMALL 60 GAL 499.99"));
            notes.addRowFromMap(row("ReminderID", 9L, "EmpID", "JAS",
                    "IRNotes", "SOLINOID CUT OFF SA-4734-24"));
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM internal_reminders",
                    rs -> rs.getLong(1)));

            var full = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT shop_id, emp_id, notes, ir_date, ir_time"
                    + " FROM internal_reminders"
                    + " WHERE internal_reminder_id ="
                    + " (SELECT MIN(internal_reminder_id) FROM"
                    + " internal_reminders)",
                    rs -> new Object[] {rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getTimestamp(4),
                            rs.getTimestamp(5)});
            assertEquals(1L, (Long) full[0], "shop-scoped");
            assertEquals("E1", full[1], "emp_id carries the legacy code");
            assertEquals("QUEST AIR TANK", full[2]);
            assertEquals(Timestamp.valueOf("2001-03-15 08:30:00"),
                    full[3], "IRDate lands as its timestamp");
            assertEquals(Timestamp.valueOf("2001-03-15 08:30:00"),
                    full[4], "IRTime lands as its timestamp");

            // the null-EmpID multi-line MEMO row: notes verbatim,
            // emp_id NULL (the import_reminders.py null rule).
            var memo = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT emp_id, notes, ir_date, ir_time"
                    + " FROM internal_reminders WHERE notes LIKE"
                    + " 'BIG COMP.%'",
                    rs -> new Object[] {rs.getString(1), rs.getString(2),
                            rs.getObject(3), rs.getObject(4)});
            assertNull(memo[0], "null EmpID stays NULL");
            assertEquals("BIG COMP. 1500.00\nSMALL 60 GAL 499.99",
                    memo[1], "multi-line MEMO carries over verbatim");
            assertNull(memo[2], "null IRDate stays NULL");
            assertNull(memo[3], "null IRTime stays NULL");

            // the generic loop's traceability rule.
            assertEquals(3L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'internal_reminder'"
                    + " AND external_table = 'tblInternalReminders'",
                    rs -> rs.getLong(1)));
        }
    }
}
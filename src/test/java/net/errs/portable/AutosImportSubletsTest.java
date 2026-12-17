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

/** Sublet import mapping proof: tblWOSublet lands in
 *  work_order_sublets through the dedicated F10 seen-set block —
 *  LineNo carries over verbatim (uq_wo_sublet_line), SubletCompany
 *  resolves to a vendor on a trimmed exact CompanyName match only
 *  (the Python reference's setdefault rule; a free-text mismatch
 *  stays NULL), the description falls back to the company name,
 *  null costs coalesce to 0, orphan WorkOrderID / repeat LineNo /
 *  null-LineNo rows stay in source, and no external_record_links
 *  entries are written (the canned_job_lines precedent). Runs the
 *  real importer (AutosExchange.importSnapshot) against a fresh
 *  portable store — the CLI path — like AutosImportCannedJobsTest. */
class AutosImportSubletsTest {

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
    void subletLinesImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            var customers = table(db, "tblCustomers", "CustomerID:LONG",
                    "CompanyName");
            customers.addRowFromMap(row("CustomerID", 1L,
                    "CompanyName", "SUBLET CO"));
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            var wos = table(db, "tblWorkorders", "WorkorderID",
                    "CustomerID:LONG", "Status");
            wos.addRowFromMap(row("WorkorderID", "3700",
                    "CustomerID", 1L, "Status", "Completed"));
            wos.addRowFromMap(row("WorkorderID", "3715",
                    "CustomerID", 1L, "Status", "Completed"));
            var vendors = table(db, "tblVendors", "VendorID",
                    "CompanyName");
            vendors.addRowFromMap(row("VendorID", "V1",
                    "CompanyName", "COOPER CO."));
            // snap20 shapes (the real tblWOSublet rows): a
            // null-desc line whose description falls back to the
            // company, a resolved line, a free-text company with no
            // exact vendor match (vendor_id stays NULL), a
            // blank-company line, an all-blank line (description
            // ''), an orphan WorkOrderID, an exact repeat of line 2
            // (F10 seen-set skip) and a null LineNo (stays in
            // source — uq_wo_sublet_line needs the number).
            var sublets = table(db, "tblWOSublet", "LineNo:LONG",
                    "WorkOrderID", "SubletCompany", "SubletDesc",
                    "SubletCost:MONEY", "SubletSell:MONEY",
                    "Taxable:BOOLEAN");
            sublets.addRowFromMap(row("LineNo", 2L, "WorkOrderID", "3700",
                    "SubletCompany", "COOPER CO.",
                    "SubletCost", m("60.95"), "SubletSell", m("79.24"),
                    "Taxable", false));
            sublets.addRowFromMap(row("LineNo", 3L, "WorkOrderID", "3715",
                    "SubletCompany", "COOPER CO.",
                    "SubletDesc", "MACHINE PULLEY",
                    "SubletCost", m("25.00"), "SubletSell", m("32.50"),
                    "Taxable", false));
            sublets.addRowFromMap(row("LineNo", 4L, "WorkOrderID", "3700",
                    "SubletCompany", "CARQUEST",
                    "SubletDesc", "FLY WHEEL GRIND",
                    "SubletCost", m("62.00"), "SubletSell", m("88.66"),
                    "Taxable", false));
            sublets.addRowFromMap(row("LineNo", 5L, "WorkOrderID", "3700",
                    "SubletDesc", "NO COMPANY LINE",
                    "SubletCost", m("10.00"), "SubletSell", m("15.00"),
                    "Taxable", true));
            sublets.addRowFromMap(row("LineNo", 6L, "WorkOrderID", "3700",
                    "Taxable", false));
            sublets.addRowFromMap(row("LineNo", 7L, "WorkOrderID", "9999",
                    "SubletCompany", "GHOST WORKSHOP",
                    "SubletCost", m("1.00"), "SubletSell", m("2.00"),
                    "Taxable", false));
            sublets.addRowFromMap(row("LineNo", 2L, "WorkOrderID", "3700",
                    "SubletCompany", "COOPER CO.",
                    "SubletCost", m("60.95"), "SubletSell", m("79.24"),
                    "Taxable", false));
            sublets.addRowFromMap(row("WorkOrderID", "3700",
                    "SubletCompany", "NO LINENO",
                    "SubletCost", m("1.00"), "SubletSell", m("2.00"),
                    "Taxable", false));
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // 5 of 8 land: orphan (7 on WO 9999), the exact repeat
            // (line 2) and the null LineNo stay in source.
            assertEquals(5L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM work_order_sublets",
                    rs -> rs.getLong(1)));

            // line 2: the company resolves to the vendor, the null
            // SubletDesc falls back to the company name, LineNo
            // carries over verbatim.
            var l2 = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT s.line_number, s.description, s.cost,"
                    + " s.sale_price, s.taxable, v.vendor_code"
                    + " FROM work_order_sublets s LEFT JOIN vendors v"
                    + " ON v.vendor_id = s.vendor_id"
                    + " WHERE s.line_number = 2",
                    rs -> new Object[] {rs.getInt(1), rs.getString(2),
                            rs.getBigDecimal(3), rs.getBigDecimal(4),
                            rs.getBoolean(5), rs.getString(6)});
            assertEquals(2, (Integer) l2[0], "LineNo carries over");
            assertEquals("COOPER CO.", l2[1],
                    "null SubletDesc falls back to the company");
            assertEquals(0, ((BigDecimal) l2[2]).compareTo(m("60.95")));
            assertEquals(0, ((BigDecimal) l2[3]).compareTo(m("79.24")));
            assertEquals(false, (Boolean) l2[4]);
            assertEquals("V1", l2[5], "SubletCompany resolves to the vendor");

            // line 3: the description stays verbatim.
            assertEquals("MACHINE PULLEY", net.errs.engine.EngineDb
                    .querySingle(c,
                            "SELECT description FROM work_order_sublets"
                            + " WHERE line_number = 3",
                            rs -> rs.getString(1)));

            // line 4: the free-text company has no exact vendor
            // match — vendor_id stays NULL (legacy tolerated).
            assertNull(net.errs.engine.EngineDb.querySingle(c,
                    "SELECT vendor_id FROM work_order_sublets"
                    + " WHERE line_number = 4", rs -> rs.getObject(1)),
                    "free-text mismatch stays NULL");

            // lines 5/6: blank company -> vendor NULL; the
            // all-blank line lands the empty description (NOT NULL).
            assertNull(net.errs.engine.EngineDb.querySingle(c,
                    "SELECT vendor_id FROM work_order_sublets"
                    + " WHERE line_number = 5", rs -> rs.getObject(1)));
            assertEquals(true, (Boolean) net.errs.engine.EngineDb
                    .querySingle(c,
                            "SELECT taxable FROM work_order_sublets"
                            + " WHERE line_number = 5",
                            rs -> rs.getBoolean(1)));
            assertEquals("", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT description FROM work_order_sublets"
                    + " WHERE line_number = 6", rs -> rs.getString(1)),
                    "blank company + blank desc land ''");

            // the sublet lines write no external_record_links
            // (the canned_job_lines precedent).
            assertEquals(0L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE external_table = 'tblWOSublet'",
                    rs -> rs.getLong(1)));
        }
    }
}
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
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Customer type/source import mapping proof: the legacy
 *  tblCustomers.TypeID/SourceID codes resolve through the
 *  tblCustomerTypes/tblSourceofCustomer lookup maps (the
 *  backfill_customer_source_type.py rule the CustomerTypeReport/
 *  CustomerSourceReport javadocs document: 'Ret' lands as
 *  'Retail', SourceID 0/blank stays unset, an unknown code stays
 *  NULL). The lookup tables are NOT imported as tables. A shop MDB
 *  without the lookup tables keeps the raw code (defensive
 *  fallback). Runs the real importer (AutosExchange.importSnapshot)
 *  against a fresh portable store — the CLI path — like
 *  AutosImportCannedJobsTest. */
class AutosImportCustomerTypeSourceTest {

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

    private void importShop(Path source, Path shop) throws Exception {
        Files.createDirectories(shop);
        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }
    }

    private static String customerField(java.sql.Connection c, String id,
            String col) throws java.sql.SQLException {
        return net.errs.engine.EngineDb.querySingle(c,
                "SELECT " + col + " FROM customers WHERE customer_id = " + id,
                rs -> rs.getString(1));
    }

    @Test
    void typeAndSourceCodesResolveThroughTheLookupMaps() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // snap20 lookup shapes: tblCustomerTypes 4 rows
            // (Charge/Com/Ret/Who), tblSourceofCustomer 5 rows
            // (Newspaper Flyer/Catalog/Magazine/Referral/Walk-In).
            var types = table(db, "tblCustomerTypes", "TypeID",
                    "TypeDesc");
            types.addRowFromMap(row("TypeID", "Charge",
                    "TypeDesc", "Charge Account"));
            types.addRowFromMap(row("TypeID", "Ret", "TypeDesc", "Retail"));
            var sources = table(db, "tblSourceofCustomer", "SourceID:LONG",
                    "SourceOfCustomer");
            sources.addRowFromMap(row("SourceID", 4L,
                    "SourceOfCustomer", "Referral"));
            sources.addRowFromMap(row("SourceID", 5L,
                    "SourceOfCustomer", "Walk-In"));
            var customers = table(db, "tblCustomers", "CustomerID:LONG",
                    "CompanyName", "TypeID", "SourceID:LONG");
            customers.addRowFromMap(row("CustomerID", 1L,
                    "CompanyName", "RETAIL CO", "TypeID", "Ret",
                    "SourceID", 4L));
            customers.addRowFromMap(row("CustomerID", 2L,
                    "CompanyName", "CHARGE CO", "TypeID", "Charge",
                    "SourceID", 0L));
            customers.addRowFromMap(row("CustomerID", 3L,
                    "CompanyName", "GHOST CO", "TypeID", "GHOST",
                    "SourceID", 99L));
            customers.addRowFromMap(row("CustomerID", 4L,
                    "CompanyName", "BLANK CO"));
        }

        importShop(source, shop);

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            assertEquals("Retail", customerField(c, "1", "customer_type"),
                    "TypeID 'Ret' resolves to the TypeDesc");
            assertEquals("Referral", customerField(c, "1", "customer_source"),
                    "SourceID 4 resolves to the SourceOfCustomer");
            assertEquals("Charge Account", customerField(c, "2",
                    "customer_type"));
            assertNull(customerField(c, "2", "customer_source"),
                    "legacy SourceID 0 = unset");
            assertNull(customerField(c, "3", "customer_type"),
                    "unknown TypeID stays NULL (backfill rule)");
            assertNull(customerField(c, "3", "customer_source"),
                    "unknown SourceID stays NULL (backfill rule)");
            assertNull(customerField(c, "4", "customer_type"),
                    "blank TypeID stays unset");
            assertNull(customerField(c, "4", "customer_source"),
                    "blank SourceID stays unset");
            // The lookup tables are not imported as tables and every
            // customer still links exactly once.
            assertEquals(4L, (long) net.errs.engine.EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'customer'"
                    + " AND external_table = 'tblCustomers'",
                    rs -> rs.getLong(1)));
        }
    }

    @Test
    void missingLookupTablesKeepTheRawCode() throws Exception {
        Path source = dir.resolve("bare.mdb");
        Path shop = dir.resolve("bare-shop");
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // No tblCustomerTypes/tblSourceofCustomer: a degenerate
            // MDB keeps the raw codes rather than dropping them.
            var customers = table(db, "tblCustomers", "CustomerID:LONG",
                    "CompanyName", "TypeID", "SourceID:LONG");
            customers.addRowFromMap(row("CustomerID", 1L,
                    "CompanyName", "BARE CO", "TypeID", "Ret",
                    "SourceID", 4L));
        }

        importShop(source, shop);

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            assertEquals("Ret", customerField(c, "1", "customer_type"),
                    "no lookup table: the raw code stays");
            assertEquals("4", customerField(c, "1", "customer_source"),
                    "no lookup table: the raw SourceID stays");
        }
    }
}
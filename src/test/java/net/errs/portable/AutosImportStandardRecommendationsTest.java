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

/** Standard-recommendations import mapping proof: legacy
 *  tblStandardRecommendations (frmStrdRec, migration 0019) lands in
 *  standard_recommendations through the generic mapping — RecTitle
 *  carries over verbatim, a blank title keeps the row in source (the
 *  NOT NULL rule, the labor_codes Title precedent) and a null
 *  RecDetail lands as '' (the ERRS column is NOT NULL). Every row is
 *  shop-scoped and traced through external_record_links. The shop
 *  MDB carries 0 rows, so the fixture pins the shapes the maintained
 *  form writes. Runs the real importer (AutosExchange.importSnapshot)
 *  against a fresh portable store — the CLI path — like
 *  AutosImportCannedJobsTest. */
class AutosImportStandardRecommendationsTest {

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
    void standardRecommendationsImport() throws Exception {
        Path source = dir.resolve("source.mdb");
        Path shop = dir.resolve("shop");
        Files.createDirectories(shop);
        try (var db = DatabaseBuilder.create(
                Database.FileFormat.V2000, source.toFile())) {
            table(db, "tblCustomers", "CustomerID:LONG", "CompanyName");
            table(db, "tblVehicles", "Vehicle ID:LONG", "CustomerID:LONG");
            table(db, "tblWorkorders", "WorkorderID", "CustomerID:LONG",
                    "Status");
            // frmStrdRec shapes (RecID/RecTitle/RecDetail): a full
            // row, a blank-title row (stays in source — rec_title is
            // NOT NULL) and a null-detail row (lands as '').
            var recs = table(db, "tblStandardRecommendations",
                    "RecID:LONG", "RecTitle", "RecDetail");
            recs.addRowFromMap(row("RecID", 1L, "RecTitle",
                    "INSPECTION", "RecDetail",
                    "Check brakes, tires and lights."));
            recs.addRowFromMap(row("RecID", 2L, "RecTitle", "",
                    "RecDetail", "BLANK TITLE"));
            recs.addRowFromMap(row("RecID", 3L, "RecTitle", "LUBE",
                    "RecDetail", null));
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            PortableStore.initialize(c);
            MigrationRunner.run(c, 1);
            AutosExchange.importSnapshot(c, source, "company", 1);
        }

        try (var c = java.sql.DriverManager.getConnection(
                PortableStore.url(shop), "sa", "")) {
            // 2 of 3 land: the blank-title row stays in source.
            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM standard_recommendations",
                    rs -> rs.getLong(1)));

            var insp = net.errs.engine.EngineDb.querySingle(c,
                    "SELECT shop_id, rec_title, rec_detail"
                    + " FROM standard_recommendations"
                    + " WHERE rec_title = 'INSPECTION'",
                    rs -> new Object[] {rs.getLong(1), rs.getString(2),
                            rs.getString(3)});
            assertEquals(1L, (Long) insp[0], "shop-scoped");
            assertEquals("Check brakes, tires and lights.", insp[2]);

            // the null RecDetail lands as '' (NOT NULL column).
            assertEquals("", net.errs.engine.EngineDb.querySingle(c,
                    "SELECT rec_detail FROM standard_recommendations"
                    + " WHERE rec_title = 'LUBE'",
                    rs -> rs.getString(1)),
                    "null RecDetail lands as ''");

            assertEquals(2L, (long) net.errs.engine.EngineDb.querySingle(
                    c, "SELECT COUNT(*) FROM external_record_links"
                    + " WHERE entity_type = 'standard_recommendation'"
                    + " AND external_table = 'tblStandardRecommendations'",
                    rs -> rs.getLong(1)));
        }
    }
}
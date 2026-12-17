package net.errs.internal.inspection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.web.ShopContext;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Round-8 parity: the four legacy tblWOSafe rows (the shop MDB's
 * complete safety-inspection population) must map column-for-column
 * onto the SAFETY template through {@link
 * InspectionService#mapLegacyWOSafeRow}. Ground truth is the exact
 * mdb-export of autosdata_20260129_044001.mdb tblWOSafe:
 *
 * <pre>
 * WorkOrderID,RFTread,LFTread,RRTread,LRTread,SpareTread,RFPSI,LFPSI,RRPSI,LRPSI,SparePSI,BrkF,BrkR,Battery,Coolant,ChassisLube,AirFilter,TransFluid,DiffAxelFluid,PSFluid,WasherFluid,BrkFluid,BatteryWater,Wipers,BeltsHoses,Carwash
 * "4946",,,,,,0,0,0,0,0,,,,,,,,,,,,,,,
 * "9734",,,,,,0,0,0,0,0,,,,,,,,,,,,,,,
 * "17019",,,,,,0,0,0,0,0,,,,,,,,,,,,,,,
 * "17888","12/32","12/32","12/32","12/32",,80,80,80,80,0,"n/a","n/a","ok","ok",,"ok","n/a","n/a","n/a","n/a","n/a","ok","n/a","ok","n/a"
 * </pre>
 *
 * <p>The legacy work orders exist in the dev DB, but this test never
 * asserts against them: it plants R8WOSMAP-marked fixture work orders
 * carrying the same legacy WO numbers, maps the exported rows onto
 * them, and removes every fixture. Proof here, not in the dev DB.</p>
 */
@SpringBootTest
@ActiveProfiles("dev")
class InspectionLegacyMappingTest {

    /** Exact tblWOSafe export column order (mdb-export header). */
    private static final List<String> COLUMNS = List.of(
            "WorkOrderID", "RFTread", "LFTread", "RRTread", "LRTread",
            "SpareTread", "RFPSI", "LFPSI", "RRPSI", "LRPSI", "SparePSI",
            "BrkF", "BrkR", "Battery", "Coolant", "ChassisLube",
            "AirFilter", "TransFluid", "DiffAxelFluid", "PSFluid",
            "WasherFluid", "BrkFluid", "BatteryWater", "Wipers",
            "BeltsHoses", "Carwash");

    /** The four exported rows, cell-for-cell (blanks as ""). */
    private static final List<List<String>> ROWS = List.of(
            List.of("4946", "", "", "", "", "", "0", "0", "0", "0", "0",
                    "", "", "", "", "", "", "", "", "", "", "", "", "",
                    "", ""),
            List.of("9734", "", "", "", "", "", "0", "0", "0", "0", "0",
                    "", "", "", "", "", "", "", "", "", "", "", "", "",
                    "", ""),
            List.of("17019", "", "", "", "", "", "0", "0", "0", "0", "0",
                    "", "", "", "", "", "", "", "", "", "", "", "", "",
                    "", ""),
            List.of("17888", "12/32", "12/32", "12/32", "12/32", "",
                    "80", "80", "80", "80", "0", "n/a", "n/a", "ok", "ok",
                    "", "ok", "n/a", "n/a", "n/a", "n/a", "n/a", "ok",
                    "n/a", "ok", "n/a"));

    /** Marker prefix: fixture WO numbers never collide with the real
     *  legacy-imported work orders in the dev shop. */
    private static final String MARKER = "R8WOSMAP-";

    @Autowired
    InspectionService inspections;
    @Autowired
    ShopContext shop;
    @Autowired
    javax.sql.DataSource ds;

    private final List<Long> inspectionIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<Long> assetIds = new ArrayList<>();
    private final List<Long> customerIds = new ArrayList<>();
    private final List<Long> shopIds = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (long id : inspectionIds) {
            exec("DELETE FROM inspection_results"
                    + " WHERE inspection_id = ?", id);
            exec("DELETE FROM inspections WHERE inspection_id = ?", id);
        }
        for (long id : woIds) {
            exec("DELETE FROM work_orders WHERE work_order_id = ?", id);
        }
        for (long id : assetIds) {
            exec("DELETE FROM assets WHERE asset_id = ?", id);
        }
        for (long id : customerIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", id);
        }
        for (long id : shopIds) {
            exec("DELETE FROM shops WHERE shop_id = ?", id);
        }
        inspectionIds.clear();
        woIds.clear();
        assetIds.clear();
        customerIds.clear();
        shopIds.clear();
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private long insert(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql,
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** One exported row as a column -> value map (WorkOrderID kept). */
    private static Map<String, String> rowMap(List<String> row) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < COLUMNS.size(); i++) {
            map.put(COLUMNS.get(i), row.get(i));
        }
        return map;
    }

    /** Fixture WO carrying one legacy WO number in the dev shop. */
    private long[] woFixture(String legacyNumber) throws Exception {
        long cid = insert("INSERT INTO customers (customer_kind,"
                + " first_name, last_name) VALUES ('person', 'R8WOSL', 'Person')");
        customerIds.add(cid);
        long aid = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", MARKER + legacyNumber + "-UNIT");
        assetIds.add(aid);
        long wid = insert("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, asset_id, status,"
                + " received_at) VALUES (?, ?, ?, ?, 'completed', NOW(6))",
                shop.shopId(), MARKER + legacyNumber, cid, aid);
        woIds.add(wid);
        return new long[] {cid, aid, wid};
    }

    /** The three near-empty rows: only the five PSI cells (0) map. */
    @Test
    void psiZeroRowsMapToFiveNumericZeroResults() throws Exception {
        for (List<String> row : List.of(ROWS.get(0), ROWS.get(1),
                ROWS.get(2))) {
            String legacyNumber = row.get(0);
            long[] f = woFixture(legacyNumber);
            long inspectionId =
                    inspections.mapLegacyWOSafeRow(MARKER + legacyNumber,
                            rowMap(row));
            inspectionIds.add(inspectionId);
            InspectionService.InspectionDetail detail =
                    inspections.inspection(inspectionId, f[2]);
            assertEquals("SAFETY", detail.header().templateCode(),
                    "legacy row " + legacyNumber + " maps onto SAFETY");
            assertEquals(f[2], detail.header().workOrderId());
            assertEquals(f[1], detail.header().assetId());
            assertEquals(5, detail.results().size(),
                    "legacy row " + legacyNumber
                    + " carries only the five PSI=0 cells");
            for (InspectionService.ResultRow r : detail.results()) {
                assertTrue(r.itemCode().endsWith("PSI"),
                        "only PSI cells recorded, got " + r.itemCode());
                assertEquals(0, r.numberValue().compareTo(BigDecimal.ZERO),
                        "PSI cell recorded as numeric 0");
                assertNull(r.textValue());
            }
        }
    }

    /** The fully populated row: every non-blank legacy cell maps with
     *  the right value kind; blanks (SpareTread, ChassisLube) stay out. */
    @Test
    void populatedRowMapsColumnForColumn() throws Exception {
        List<String> row = ROWS.get(3);
        long[] f = woFixture(row.get(0));
        long inspectionId =
                inspections.mapLegacyWOSafeRow(MARKER + row.get(0),
                        rowMap(row));
        inspectionIds.add(inspectionId);
        InspectionService.InspectionDetail detail =
                inspections.inspection(inspectionId, f[2]);
        assertEquals("SAFETY", detail.header().templateCode());
        assertEquals(f[2], detail.header().workOrderId());
        assertEquals(f[1], detail.header().assetId());
        // Expected: 4 treads + 5 PSI + 14 checks = 23 rows; the two
        // blank legacy cells (SpareTread, ChassisLube) produce none.
        assertEquals(23, detail.results().size(),
                "every non-blank tblWOSafe cell maps to a result row");
        Map<String, InspectionService.ResultRow> byCode =
                new LinkedHashMap<>();
        for (InspectionService.ResultRow r : detail.results()) {
            byCode.put(r.itemCode(), r);
            assertFalse(r.itemCode().equals("SpareTread")
                            || r.itemCode().equals("ChassisLube"),
                    "blank legacy cells must not produce result rows");
        }
        // Tread cells: text, exactly as typed.
        for (String code : List.of("RFTread", "LFTread", "RRTread",
                "LRTread")) {
            assertEquals("12/32", byCode.get(code).textValue(),
                    code + " maps as text 12/32");
            assertNull(byCode.get(code).numberValue());
        }
        // PSI cells: numeric.
        for (String code : List.of("RFPSI", "LFPSI", "RRPSI", "LRPSI")) {
            assertEquals(0, byCode.get(code).numberValue()
                            .compareTo(new BigDecimal("80")),
                    code + " maps as numeric 80");
        }
        assertEquals(0, byCode.get("SparePSI").numberValue()
                        .compareTo(BigDecimal.ZERO),
                "SparePSI maps as numeric 0");
        // Check cells: text, n/a and ok preserved verbatim.
        Map<String, String> checks = Map.ofEntries(
                Map.entry("BrkF", "n/a"), Map.entry("BrkR", "n/a"),
                Map.entry("Battery", "ok"), Map.entry("Coolant", "ok"),
                Map.entry("AirFilter", "ok"),
                Map.entry("TransFluid", "n/a"),
                Map.entry("DiffAxelFluid", "n/a"),
                Map.entry("PSFluid", "n/a"),
                Map.entry("WasherFluid", "n/a"),
                Map.entry("BrkFluid", "n/a"),
                Map.entry("BatteryWater", "ok"),
                Map.entry("Wipers", "n/a"),
                Map.entry("BeltsHoses", "ok"),
                Map.entry("Carwash", "n/a"));
        for (Map.Entry<String, String> e : checks.entrySet()) {
            assertEquals(e.getValue(), byCode.get(e.getKey()).textValue(),
                    e.getKey() + " maps verbatim");
        }
        assertEquals(checks.size() + 9, byCode.size(),
                "14 checks + 4 treads + 5 PSI = 23 mapped cells");
    }

    /** Mapping contract: unknown columns, missing WO number and
     *  unknown/foreign WO numbers fail with typed exceptions, never
     *  partial state. */
    @Test
    void mappingRejectsBadInputWithTypedExceptions() throws Exception {
        List<String> row = ROWS.get(0);
        // unknown column
        Map<String, String> bad = rowMap(row);
        bad.put("BogusColumn", "x");
        assertThrows(ErrsException.Validation.class,
                () -> inspections.mapLegacyWOSafeRow(
                        MARKER + row.get(0), bad));
        // missing WO number
        assertThrows(ErrsException.Validation.class,
                () -> inspections.mapLegacyWOSafeRow("  ", rowMap(row)));
        // unknown WO number
        assertThrows(ErrsException.NotFound.class,
                () -> inspections.mapLegacyWOSafeRow(
                        MARKER + "ZZZNOSUCH", rowMap(row)));
        // foreign shop WO number
        long foreignShop = insert("INSERT INTO shops (name)"
                + " VALUES ('TEST SHOP R8WOSL isolation')");
        shopIds.add(foreignShop);
        long cid = insert("INSERT INTO customers (customer_kind,"
                + " first_name, last_name) VALUES ('person', 'R8WOSLX',"
                + " 'Person')");
        customerIds.add(cid);
        long aid = insert("INSERT INTO assets (asset_kind, unit_number)"
                + " VALUES ('vehicle', ?)", MARKER + "X-UNIT");
        assetIds.add(aid);
        long wid = insert("INSERT INTO work_orders (shop_id,"
                + " work_order_number, customer_id, asset_id, status,"
                + " received_at) VALUES (?, ?, ?, ?, 'completed', NOW(6))",
                foreignShop, MARKER + row.get(0), cid, aid);
        woIds.add(wid);
        assertThrows(ErrsException.NotFound.class,
                () -> inspections.mapLegacyWOSafeRow(
                        MARKER + row.get(0), rowMap(row)));
        // Nothing was recorded by any rejected call.
        assertEquals(0, countInspections(),
                "rejected mappings record nothing");
    }

    /** The dev shop's four real legacy WOs are untouched: zero
     *  inspections exist for them before and after this class ran
     *  (the fixtures above are marked and removed). */
    @Test
    void realLegacyWorkOrdersStayUntouched() throws Exception {
        for (String legacyNumber : List.of("4946", "9734", "17019",
                "17888")) {
            assertEquals(0, countInspectionsForWoNumber(legacyNumber),
                    "no inspection may exist for bare legacy WO number "
                    + legacyNumber + " (fixture WO numbers are marked)");
        }
    }

    private long countInspections() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM inspections i"
                     + " JOIN work_orders w"
                     + " ON w.work_order_id = i.work_order_id"
                     + " WHERE w.work_order_number LIKE ?")) {
            ps.setString(1, MARKER + "%");
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long countInspectionsForWoNumber(String number)
            throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM inspections i"
                     + " JOIN work_orders w"
                     + " ON w.work_order_id = i.work_order_id"
                     + " WHERE w.work_order_number = ?")) {
            ps.setString(1, number);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** Sanity: the embedded rows match the exported CSV shape. */
    @Test
    void embeddedRowsHaveTheExportedShape() {
        assertEquals(26, COLUMNS.size());
        for (List<String> row : ROWS) {
            assertEquals(COLUMNS.size(), row.size(),
                    "row must carry every exported column");
        }
        assertEquals(4, ROWS.size(), "the MDB carries exactly four rows");
        assertTrue(ROWS.stream().allMatch(
                r -> r.get(0).matches("\\d+")),
                "legacy WorkOrderID values are numeric text");
    }
}
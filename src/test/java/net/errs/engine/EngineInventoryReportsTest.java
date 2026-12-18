package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.inventory.CannedJobListReport;
import net.errs.internal.reports.inventory.CannedUsageReport;
import net.errs.internal.reports.inventory.CompleteInventoryListReport;
import net.errs.internal.reports.inventory.CoreUsageReport;
import net.errs.internal.reports.inventory.InventoryNonRoReport;
import net.errs.internal.reports.inventory.InventoryOnOrderReport;
import net.errs.internal.reports.inventory.InventoryPartHistoryReport;
import net.errs.internal.reports.inventory.InventoryRoUsedReport;
import net.errs.internal.reports.inventory.InventorySelectReport;
import net.errs.internal.reports.inventory.InventorySingleRoReport;
import net.errs.internal.reports.inventory.InventoryStaleReport;
import net.errs.internal.reports.inventory.InventoryVolumeReport;
import net.errs.internal.reports.inventory.InventoryWorksheetReport;
import net.errs.internal.reports.inventory.NonTaxReport;
import net.errs.internal.reports.inventory.PartsBarcodeReport;
import net.errs.internal.reports.inventory.PartsBtiReport;
import net.errs.internal.reports.inventory.PartsCustomSubReport;
import net.errs.internal.reports.inventory.PartsListReport;
import net.errs.internal.reports.inventory.PartsPurchasedReport;
import net.errs.internal.reports.inventory.PartsSoldRetailReport;
import net.errs.internal.reports.inventory.PlGroupsReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * Parts-Inventory report families: every family executes against a
 * fresh disposable shop seeded with a known fixture (two stock
 * movements, a closed work order with taxable/non-taxable part lines,
 * non-tax labor and charges, an open purchase order, a canned job).
 * Row counts are exact, which also proves shop isolation: nothing
 * seeded for other shops can leak in.
 */
class EngineInventoryReportsTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final ReportService reports = new ReportService(new EngineHolder(
            ds, shop, new StandardEnvironment(), "ALLOW", "ON_GROSS"));

    private final String suffix =
            UUID.randomUUID().toString().substring(0, 8);

    private final CompleteInventoryListReport completeList =
            new CompleteInventoryListReport(reports);
    private final PartsBtiReport bti = new PartsBtiReport(reports);
    private final CannedJobListReport cannedList =
            new CannedJobListReport(reports);
    private final CannedUsageReport cannedUsage =
            new CannedUsageReport(reports);
    private final CoreUsageReport coreUsage = new CoreUsageReport(reports);
    private final InventoryVolumeReport volume =
            new InventoryVolumeReport(reports);
    private final InventoryNonRoReport nonRo =
            new InventoryNonRoReport(reports);
    private final InventoryOnOrderReport onOrder =
            new InventoryOnOrderReport(reports);
    private final InventoryPartHistoryReport partHistory =
            new InventoryPartHistoryReport(reports);
    private final InventoryRoUsedReport roUsed =
            new InventoryRoUsedReport(reports);
    private final InventorySelectReport selector =
            new InventorySelectReport(reports);
    private final InventorySingleRoReport singleRo =
            new InventorySingleRoReport(reports);
    private final InventoryStaleReport stale =
            new InventoryStaleReport(reports);
    private final InventoryWorksheetReport worksheet =
            new InventoryWorksheetReport(reports);
    private final NonTaxReport nonTax = new NonTaxReport(reports);
    private final PartsBarcodeReport barcode =
            new PartsBarcodeReport(reports);
    private final PartsListReport partsList = new PartsListReport(reports);
    private final PartsPurchasedReport purchased =
            new PartsPurchasedReport(reports);
    private final PartsSoldRetailReport soldRetail =
            new PartsSoldRetailReport(reports);
    private final PartsCustomSubReport customSub =
            new PartsCustomSubReport(reports);
    private final PlGroupsReport plGroups = new PlGroupsReport(reports);

    private long categoryId;
    private long priceAId;
    private long laborCodeId;
    private long woId;
    private long woPartTaxableId;
    private long poId;
    private long poLineId;
    private long cannedJobId;
    private long oldPartId;

    @BeforeEach
    void seed() throws Exception {
        TestEnv.Handles h = env.handles();
        try (Connection c = ds.getConnection()) {
            categoryId = TestEnv.insertReturnKey(c,
                    "INSERT INTO part_categories (name, category_code)"
                    + " VALUES (?, ?)", "TESTCAT-" + suffix,
                    "TCAT-" + suffix);
            EngineDb.exec(c, "UPDATE parts SET category_id = ?"
                    + " WHERE part_id = ?", categoryId, h.partStockId());
            priceAId = TestEnv.insertReturnKey(c,
                    "INSERT INTO price_levels (shop_id, code, description)"
                    + " VALUES (?, 'A', 'test retail')", h.shopId());
            EngineDb.exec(c, "INSERT INTO part_prices (part_id,"
                    + " price_level_id, unit_price) VALUES (?, ?, 10.00)",
                    h.partStockId(), priceAId);
            laborCodeId = TestEnv.insertReturnKey(c,
                    "INSERT INTO labor_codes (code, title) VALUES (?, ?)",
                    "TLAB-" + suffix, "Test Labor");

            // Movements (insertion order fixes the last-cost tiebreak):
            // +5 @4.00 800d ago, +4 @3.50 799d ago (PO receipt),
            // -2 @4.00 now (sale, linked to WO line), -1 @4.00 now.
            EngineDb.exec(c, "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " unit_cost, reference, occurred_at) VALUES (?, ?,"
                    + " 5, 'receipt', 4.00, 'RCV-1',"
                    + " DATE_SUB(NOW(), INTERVAL 800 DAY))",
                    h.partStockId(), h.locationId());
            EngineDb.exec(c, "INSERT INTO purchase_orders (shop_id,"
                    + " vendor_id, purchase_order_number, status,"
                    + " ordered_at) VALUES (?, ?, ?, 'ordered',"
                    + " DATE_SUB(NOW(), INTERVAL 799 DAY))",
                    h.shopId(), h.vendorId(), "TPO-" + suffix);
            // re-query the PO id, then insert its line.
            poId = EngineDb.querySingle(c,
                    "SELECT purchase_order_id FROM purchase_orders"
                    + " WHERE shop_id = ? AND purchase_order_number = ?",
                    rs -> rs.getLong(1), h.shopId(), "TPO-" + suffix);
            poLineId = TestEnv.insertReturnKey(c,
                    "INSERT INTO purchase_order_lines (purchase_order_id,"
                    + " line_number, part_id, description, quantity_ordered,"
                    + " unit_cost) VALUES (?, 1, ?, 'filter bulk', 10, 3.50)",
                    poId, h.partStockId());
            EngineDb.exec(c, "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " unit_cost, reference, purchase_order_line_id,"
                    + " occurred_at) VALUES (?, ?, 4, 'receipt', 3.50,"
                    + " 'RCV-PO', ?, DATE_SUB(NOW(), INTERVAL 799 DAY))",
                    h.partStockId(), h.locationId(), poLineId);

            woId = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at, completed_at)"
                    + " VALUES (?, ?, ?, 'closed', NOW(), NOW())",
                    "TWO-" + suffix, h.shopId(), h.customerId());
            woPartTaxableId = TestEnv.insertReturnKey(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " unit_cost, taxable) VALUES (?, ?, 1,"
                    + " 'Oil filter', 2, 10.00, 4.00, 1)",
                    woId, h.partStockId());
            TestEnv.insertReturnKey(c,
                    "INSERT INTO work_order_parts (work_order_id, part_id,"
                    + " vendor_id, line_number, description, quantity,"
                    + " unit_price, unit_cost, taxable, core_charge,"
                    + " hazardous_charge) VALUES (?, ?, ?, 2,"
                    + " 'Non-tax part', 1, 25.00, 4.00, 0, 5.00, 2.00)",
                    woId, h.partStockId(), h.vendorId());
            EngineDb.exec(c, "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " unit_cost, reference, work_order_part_id,"
                    + " occurred_at) VALUES (?, ?, -2, 'sale', 4.00,"
                    + " 'SAL-1', ?, NOW())",
                    h.partStockId(), h.locationId(), woPartTaxableId);
            EngineDb.exec(c, "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " unit_cost, reference, occurred_at) VALUES (?, ?,"
                    + " -1, 'adjustment', 4.00, 'ADJ-1', NOW())",
                    h.partStockId(), h.locationId());
            EngineDb.exec(c, "INSERT INTO work_order_labor (work_order_id,"
                    + " labor_code_id, line_number, description,"
                    + " actual_hours, hourly_rate, taxable) VALUES (?, ?,"
                    + " 1, 'diagnosis', 1.5, 90.00, 0)",
                    woId, laborCodeId);
            EngineDb.exec(c, "INSERT INTO work_order_charges (work_order_id,"
                    + " line_number, charge_kind, description, amount,"
                    + " taxable) VALUES (?, 1, 'fee', 'shop supply fee',"
                    + " 15.50, 0)", woId);

            cannedJobId = TestEnv.insertReturnKey(c,
                    "INSERT INTO canned_jobs (code, name, active)"
                    + " VALUES (?, 'Test Canned Report Job', 1)",
                    "TCANR-" + suffix);
            EngineDb.exec(c, "INSERT INTO canned_job_lines (canned_job_id,"
                    + " line_number, line_kind, part_id, description)"
                    + " VALUES (?, 1, 'part', ?, 'filter')",
                    cannedJobId, h.partStockId());

            // A second stock part whose only movement is ancient: the
            // stale-parts fixture.
            oldPartId = TestEnv.insertReturnKey(c,
                    "INSERT INTO parts (part_number, description,"
                    + " stock_item) VALUES (?, 'old stale test part',"
                    + " TRUE)", "POLD-" + suffix);
            EngineDb.exec(c, "INSERT INTO inventory_movements (part_id,"
                    + " stock_location_id, quantity_change, movement_kind,"
                    + " unit_cost, reference, occurred_at) VALUES (?, ?,"
                    + " 3, 'receipt', 2.50, 'RCV-OLD',"
                    + " DATE_SUB(NOW(), INTERVAL 900 DAY))",
                    oldPartId, h.locationId());
        }
    }

    private ReportService.ReportResult run(ReportFamily family,
            Map<String, Object> filters) {
        return family.execute(new ReportService.ReportParams(
                null, null, filters, 0, 100, "", "asc"));
    }

    private static void num(String expected, Object actual, String what) {
        assertEquals(0, new BigDecimal(expected)
                .compareTo(new BigDecimal(actual.toString())),
                what + ": expected " + expected + " got " + actual);
    }

    private static void rows(int expected,
            ReportService.ReportResult result, String what) {
        assertEquals(expected, result.rows().size(), what + " rows");
        assertEquals(expected, result.totalCount(), what + " totalCount");
    }

    @Test
    void completeInventoryListAndVolume() {
        // Shop-scoped: the seeded stock part and the old stale part have
        // movements; nothing else does.
        var r = run(completeList, Map.of());
        rows(2, r, "complete-list");
        Map<String, Object> stockRow = r.rows().stream()
                .filter(x -> partNumber().equals(x.get("partNumber")))
                .findFirst().orElseThrow();
        num("6", stockRow.get("onHand"), "onHand 5+4-2-1");
        num("4.00", stockRow.get("unitCost"), "last cost");
        num("24.00", stockRow.get("totalValue"), "ext value");
        // scope=all lists the whole catalog including the non-stock part.
        assertTrue(run(completeList, Map.of("scope", "all")).totalCount()
                >= 3);

        var high = run(volume, Map.of("volumeClass", "high"));
        rows(1, high, "volume high");
        num("2", high.rows().get(0).get("usedQty"), "used qty");
        var low = run(volume, Map.of("volumeClass", "low"));
        // no HAVING: both parts with movements appear.
        rows(2, low, "volume low");
    }

    @Test
    void nonRoMovementReport() {
        var r = run(nonRo, Map.of());
        rows(1, r, "non-ro");
        Map<String, Object> row = r.rows().get(0);
        assertEquals("adjustment", row.get("movementKind"));
        num("-1", row.get("quantityChange"), "qty");
        num("4.00", row.get("extendedCost"), "ext cost (abs qty)");
    }

    @Test
    void onOrderAndPurchased() {
        var r = run(onOrder, Map.of());
        rows(1, r, "on-order");
        Map<String, Object> row = r.rows().get(0);
        num("10", row.get("qtyOrdered"), "ordered");
        num("4", row.get("qtyReceived"), "received");
        num("6", row.get("qtyOpen"), "open");
        num("21.00", row.get("openValue"), "open value");

        var p = run(purchased, Map.of("q", "filter bulk"));
        rows(1, p, "purchased");
        num("35.00", p.rows().get(0).get("extCost"), "ext cost");
        // vendor name filter path
        rows(1, run(purchased, Map.of("vendor", "TEST VENDOR")),
                "purchased by vendor name");
    }

    @Test
    void partHistorySingleRoAndPagination() {
        var r = run(partHistory, Map.of());
        rows(5, r, "part-history");
        // date-range filter keeps only the two NOW movements (DB-relative:
        // fixtures use DB NOW(), boundary must be DB-relative too).
        var dated = partHistory.execute(new ReportService.ReportParams(
                TestEnv.dbToday().minusDays(1), TestEnv.dbToday(),
                Map.of(), 0, 100, "", "asc"));
        rows(2, dated, "part-history dated");

        // pagination: one row per page, full count preserved.
        var page = partHistory.execute(new ReportService.ReportParams(
                null, null, Map.of(), 0, 1, "", "asc"));
        assertEquals(1, page.rows().size());
        assertEquals(5, page.totalCount());

        // single-RO requires both filters.
        assertThrows(ErrsException.Validation.class,
                () -> run(singleRo, Map.of()));
        var s = run(singleRo, Map.of("part", partNumber(),
                "wo", String.valueOf(woId)));
        // line 1 has one linked sale movement, line 2 none.
        rows(2, s, "single-ro");
    }

    @Test
    void roUsedSoldRetailCustomSubAndCore() {
        var r = run(roUsed, Map.of());
        rows(2, r, "ro-used");

        var s = run(soldRetail, Map.of());
        rows(2, s, "sold-retail");
        // line 1: 2 @ 10 sold vs price A 10; line 2: 1 @ 25 sold.
        BigDecimal extSold = BigDecimal.ZERO;
        for (Map<String, Object> row : s.rows()) {
            extSold = extSold.add((BigDecimal) row.get("extSold"));
        }
        num("45", extSold, "ext sold total");

        var c = run(customSub, Map.of());
        rows(1, c, "custom-sub");
        // the non-tax line carries a hazardous charge; the no-haz
        // variant excludes it.
        rows(0, run(customSub, Map.of("hazmat", "no")), "custom-sub nohaz");

        var k = run(coreUsage, Map.of());
        rows(1, k, "core-usage");
        num("5.00", k.rows().get(0).get("extendedCore"), "ext core");
    }

    @Test
    void nonTaxAndPlGroups() {
        var r = run(nonTax, Map.of());
        rows(1, r, "non-tax");
        Map<String, Object> row = r.rows().get(0);
        num("25.00", row.get("nonTaxParts"), "non-tax parts");
        num("135.00", row.get("nonTaxLabor"), "non-tax labor");
        num("15.50", row.get("nonTaxCharges"), "non-tax charges");
        num("175.50", row.get("nonTaxTotal"), "non-tax total");
        num("175.50", r.totals().get("nonTaxTotal"), "non-tax total row");
        // each scope keeps exactly this work order.
        for (String scope : List.of("parts", "labor", "supplies")) {
            rows(1, run(nonTax, Map.of("scope", scope)),
                    "non-tax scope " + scope);
        }

        var g = run(plGroups, Map.of());
        rows(2, g, "pl-groups all");
        Map<String, Object> partsRow = g.rows().stream()
                .filter(x -> "PARTS".equals(x.get("groupKind")))
                .findFirst().orElseThrow();
        num("45", partsRow.get("revenue"), "parts revenue");
        num("12", partsRow.get("cost"), "parts cost");
        num("33", partsRow.get("margin"), "parts margin");
        Map<String, Object> laborRow = g.rows().stream()
                .filter(x -> "LABOR".equals(x.get("groupKind")))
                .findFirst().orElseThrow();
        num("135", laborRow.get("revenue"), "labor revenue");
        rows(1, run(plGroups, Map.of("scope", "parts")), "pl-groups parts");
        rows(1, run(plGroups, Map.of("scope", "labor")), "pl-groups labor");
    }

    @Test
    void worksheetStaleAndSelector() {
        var w = run(worksheet, Map.of("q", "POLD-" + suffix));
        rows(1, w, "worksheet");
        num("3", w.rows().get(0).get("onHand"), "worksheet on hand");

        var s = run(stale, Map.of("staleDays", "365",
                "q", "POLD-" + suffix));
        rows(1, s, "stale");
        Map<String, Object> row = s.rows().get(0);
        num("3", row.get("onHand"), "stale on hand");
        assertTrue(new BigDecimal(row.get("daysStale").toString())
                .intValue() >= 899, "days stale");

        // selector: exact part-number search; stock-only narrows further.
        var sel = run(selector, Map.of("q", partNumber()));
        rows(1, sel, "selector");
        num("10.00", sel.rows().get(0).get("priceA"), "price A");
        rows(1, run(selector, Map.of("q", partNumber(),
                "stockOnly", "1")), "selector stock only");
        rows(0, run(selector, Map.of("q", partNumber(),
                "stockOnly", "1", "category", "no-such-category")),
                "selector category miss");
    }

    @Test
    void barcodePartsListAndBti() {
        var b = run(barcode, Map.of("q", partNumber()));
        rows(1, b, "barcode");
        num("10.00", b.rows().get(0).get("priceA"), "barcode price A");

        var l = run(partsList, Map.of("q", partNumber(),
                "category", "TESTCAT-" + suffix));
        rows(1, l, "parts-list with category");
        // without mode excludes the category members.
        rows(0, run(partsList, Map.of("q", partNumber(),
                "category", "TESTCAT-" + suffix, "mode", "without")),
                "parts-list without category");

        var t = run(bti, Map.of("q", partNumber()));
        rows(1, t, "bti");
        Map<String, Object> row = t.rows().get(0);
        num("6", row.get("onHand"), "bti on hand");
        num("24.00", row.get("extendedCost"), "bti ext cost");
        num("60.00", row.get("extendedRetail"), "bti ext retail");
        num("6", row.get("margin"), "bti margin");
        num("6", row.get("onOrder"), "bti on order");
    }

    @Test
    void cannedListAndUsage() {
        var l = run(cannedList, Map.of("q", "TCANR-" + suffix));
        rows(1, l, "canned-list");
        num("1", l.rows().get(0).get("partLines"), "canned part lines");

        var u = run(cannedUsage, Map.of("q", "TCANR-" + suffix));
        rows(1, u, "canned-usage");
        // the seeded closed WO consumed the canned job's part.
        num("1", u.rows().get(0).get("woUsageCount"), "canned WO usage");
    }

    private String partNumber() {
        try (java.sql.Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT part_number FROM parts WHERE part_id = ?",
                    rs -> rs.getString(1), env.handles().partStockId());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void closeFixtures() throws Exception {
        // fx-fix-fixture-hygiene: env closure removes the shop, the
        // priced part and the WO/PO fixtures; the old part, the
        // category and the labor code are global planters (the
        // category outlives the part that references it).
        TestEnv.closeAll(env);
        TestEnv.deletePartFixtures(ds, oldPartId);
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "DELETE FROM part_categories WHERE"
                    + " category_id = ?", categoryId);
            EngineDb.exec(c, "DELETE FROM canned_job_lines WHERE"
                    + " labor_code_id = ?", laborCodeId);
            EngineDb.exec(c, "DELETE FROM labor_prices WHERE"
                    + " labor_code_id = ?", laborCodeId);
            EngineDb.exec(c, "DELETE FROM labor_codes WHERE"
                    + " labor_code_id = ?", laborCodeId);
        }
    }
}
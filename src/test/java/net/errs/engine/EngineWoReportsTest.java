package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.wo.FinishedJobsReport;
import net.errs.internal.reports.wo.InvoiceSummaryReport;
import net.errs.internal.reports.wo.QeEstimateReport;
import net.errs.internal.reports.wo.QeLaborSubReport;
import net.errs.internal.reports.wo.QePartsSubReport;
import net.errs.internal.reports.wo.RennWorksheetReport;
import net.errs.internal.reports.wo.RoTotalsReport;
import net.errs.internal.reports.wo.ServiceWriterReport;
import net.errs.internal.reports.wo.SubletDetailReport;
import net.errs.internal.reports.wo.TireDepotReport;
import net.errs.internal.reports.wo.WarrantyReport;
import net.errs.internal.reports.wo.WoAllOpenReport;
import net.errs.internal.reports.wo.WoClosedBalanceReport;
import net.errs.internal.reports.wo.WoDeletedReport;
import net.errs.internal.reports.wo.WoEstimateReport;
import net.errs.internal.reports.wo.WoEstRevisionsReport;
import net.errs.internal.reports.wo.WoInvoiceClosedReport;
import net.errs.internal.reports.wo.WoInvoiceNhReport;
import net.errs.internal.reports.wo.WoInvoiceReport;
import net.errs.internal.reports.wo.WoSubletFamilyReport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * WO report families integration test (kb/12-report-matrix WO scope).
 *
 * <p>Fixtures are created in a FRESH disposable shop (TestEnv) — never
 * the historical population. Rows are inserted directly (read-only
 * browsing fixtures); monetary expectations mirror WoCalculator line
 * semantics: round2 per line, HALF_UP, exact summation.
 */
class EngineWoReportsTest {

    static final DataSource DS = TestEnv.dataSource();
    static TestEnv.Env env;
    static TestEnv.Env otherEnv;
    static long shopId;
    static long otherShopId;
    static long customerId;
    static long assetId;
    static long emp1Id;
    static long emp2Id;
    static long woOpen;      // labor+parts+sublet, warranty lines
    static long woInvoiced;  // completed + invoice INV2
    static long woClosed;    // closed + invoice INV3 + partial payment
    static long woDeleted;   // soft-deleted
    static long woEstLink;   // open WO linked to estimate EST1
    static long estimateId;  // EST1: labor + part - discount
    static long inv2Id;
    static long inv3Id;
    static long paymentId;
    static ReportService reports;

    // families under test
    static WoInvoiceReport woInvoice;
    static WoInvoiceClosedReport woInvoiceClosed;
    static WoInvoiceNhReport woInvoiceNh;
    static WoEstimateReport woEstimate;
    static QeEstimateReport qeEstimate;
    static WoAllOpenReport woAllOpen;
    static WoDeletedReport woDeletedReport;
    static FinishedJobsReport finishedJobs;
    static InvoiceSummaryReport invoiceSummary;
    static WoClosedBalanceReport woClosedBalance;
    static RoTotalsReport roTotals;
    static ServiceWriterReport serviceWriter;
    static SubletDetailReport subletDetail;
    static WarrantyReport warranty;
    static WoEstRevisionsReport woEstRevisions;
    static WoSubletFamilyReport woSubletFamily;
    static TireDepotReport tireDepot;
    static QeLaborSubReport qeLaborSub;
    static QePartsSubReport qePartsSub;
    static RennWorksheetReport rennWorksheet;

    static final String SUFFIX =
            Long.toString(System.nanoTime() % 100000000L);

    @BeforeAll
    static void seed() {
        env = TestEnv.newEnv();
        otherEnv = TestEnv.newEnv();
        shopId = env.handles().shopId();
        otherShopId = otherEnv.handles().shopId();
        customerId = env.handles().customerId();

        reports = new ReportService(new EngineHolder(DS,
                new ShopContext(DS, shopId),
                new StandardEnvironment(), "REJECT", "ON_GROSS"));

        woInvoice = new WoInvoiceReport(reports);
        woInvoiceClosed = new WoInvoiceClosedReport(reports);
        woInvoiceNh = new WoInvoiceNhReport(reports);
        woEstimate = new WoEstimateReport(reports);
        qeEstimate = new QeEstimateReport(reports);
        woAllOpen = new WoAllOpenReport(reports);
        woDeletedReport = new WoDeletedReport(reports);
        finishedJobs = new FinishedJobsReport(reports);
        invoiceSummary = new InvoiceSummaryReport(reports);
        woClosedBalance = new WoClosedBalanceReport(reports);
        roTotals = new RoTotalsReport(reports);
        serviceWriter = new ServiceWriterReport(reports);
        subletDetail = new SubletDetailReport(reports);
        warranty = new WarrantyReport(reports);
        woEstRevisions = new WoEstRevisionsReport(reports);
        woSubletFamily = new WoSubletFamilyReport(reports);
        tireDepot = new TireDepotReport(reports);
        qeLaborSub = new QeLaborSubReport(reports);
        qePartsSub = new QePartsSubReport(reports);
        rennWorksheet = new RennWorksheetReport(reports);

        try (Connection c = DS.getConnection()) {
            assetId = EngineDb.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number,"
                    + " manufacturer, model) VALUES ('vehicle', ?, 'Ford',"
                    + " 'F150')", "TUNIT-" + SUFFIX);
            emp1Id = EngineDb.insertReturnKey(c,
                    "INSERT INTO employees (employee_code, first_name,"
                    + " last_name) VALUES (?, 'W', 'One')",
                    "WONE-" + SUFFIX);
            emp2Id = EngineDb.insertReturnKey(c,
                    "INSERT INTO employees (employee_code, first_name,"
                    + " last_name) VALUES (?, 'W', 'Two')",
                    "WTWO-" + SUFFIX);

            // EST1: labor 120.00 + part 31.00 - discount 10.00 = 141.00
            estimateId = EngineDb.insertReturnKey(c,
                    "INSERT INTO estimates (estimate_number, shop_id,"
                    + " customer_id, asset_id, status) VALUES (?, ?, ?,"
                    + " ?, 'sent')", "TEST-" + SUFFIX, shopId, customerId,
                    assetId);
            estLine(c, estimateId, 1, "labor", "Est labor", 1, "120.0000");
            estLine(c, estimateId, 2, "part", "Est part", 2, "15.5000");
            estLine(c, estimateId, 3, "discount", "Est discount", 1,
                    "10.0000");

            // WO1: open, writer emp1
            woOpen = newWo(c, "TOPEN-" + SUFFIX, "open", customerId,
                    assetId, emp1Id, null, false);
            labor(c, woOpen, 1, 2.5, "80.0000", 1, 0);   // 200.00
            labor(c, woOpen, 2, 1.25, "80.0000", 1, 0);  // 100.00
            labor(c, woOpen, 3, 0.5, "80.0000", 1, 1);   // 40.00 warranty
            // part: round(2*50.005)=100.01 + haz 5.00 = 105.01 (warranty)
            part(c, woOpen, 1, 2, "50.0050", "0", "5.0000", "0", 1);
            part(c, woOpen, 2, 1, "10.0000", "0", "0", "0", 0);
            sublet(c, woOpen, 1, "150.0000", "150.0000");

            // WO2: invoiced, writer emp1, completed now
            woInvoiced = newWo(c, "TINV-" + SUFFIX, "invoiced", customerId,
                    assetId, emp1Id, null, false, true);
            labor(c, woInvoiced, 1, 2, "100.0000", 1, 0); // 200.00
            // part: round(3*20.005)=60.02 + haz 2.00 = 62.02
            part(c, woInvoiced, 1, 3, "20.0050", "0", "2.0000", "0", 0);
            sublet(c, woInvoiced, 1, "0", "75.0000");
            inv2Id = insertInvoice(c, "TINVNO-" + SUFFIX, woInvoiced,
                    "337.02", "26.96", "363.98");
            invLine(c, inv2Id, 1, "labor", "Labor", 2, "100.0000",
                    "200.00");
            invLine(c, inv2Id, 2, "part", "Part", 3, "20.0050", "62.02");
            invLine(c, inv2Id, 3, "sublet", "Sublet", 1, "75.0000",
                    "75.00");

            // WO3: closed, writer emp2, invoice INV3 90.00, paid 50.00
            woClosed = newWo(c, "TCLOSED-" + SUFFIX, "closed", customerId,
                    assetId, emp2Id, null, false, true);
            labor(c, woClosed, 1, 1, "90.0000", 1, 0); // 90.00
            inv3Id = insertInvoice(c, "TCINVNO-" + SUFFIX, woClosed,
                    "90.00", "0.00", "90.00");
            invLine(c, inv3Id, 1, "labor", "Labor", 1, "90.0000", "90.00");
            paymentId = EngineDb.insertReturnKey(c,
                    "INSERT INTO customer_payments (shop_id, customer_id,"
                    + " payment_kind, payment_method, amount, received_at,"
                    + " reference) VALUES (?, ?, 'receipt', 'cash', 50.00,"
                    + " NOW(6), ?)", shopId, customerId, "TPAY-" + SUFFIX);
            EngineDb.exec(c,
                    "INSERT INTO customer_payment_allocations"
                    + " (customer_payment_id, invoice_id, customer_id,"
                    + " amount) VALUES (?, ?, ?, 50.00)",
                    paymentId, inv3Id, customerId);

            // WO4: deleted
            woDeleted = newWo(c, "TDEL-" + SUFFIX, "open", customerId,
                    assetId, null, null, true);

            // WO5: open, linked to EST1, writer emp2
            woEstLink = newWo(c, "TESTLINK-" + SUFFIX, "open", customerId,
                    assetId, emp2Id, estimateId, false);

            // other shop: an open WO that must NOT appear in this shop
            EngineDb.exec(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at) VALUES (?, ?,"
                    + " ?, 'open', NOW(6))",
                    "TOTHER-" + SUFFIX, otherShopId,
                    otherEnv.handles().customerId());
        } catch (Exception e) {
            throw new IllegalStateException("WO report fixture failed", e);
        }
    }

    // ---- fixture helpers (direct inserts; disposable DB) ----

    static long newWo(Connection c, String number, String status,
            long custId, Long asset, Long emp, Long est, boolean deleted)
            throws Exception {
        return newWo(c, number, status, custId, asset, emp, est, deleted,
                false);
    }

    static long newWo(Connection c, String number, String status,
            long custId, Long asset, Long emp, Long est, boolean deleted,
            boolean completed) throws Exception {
        return EngineDb.insertReturnKey(c,
                "INSERT INTO work_orders (work_order_number, shop_id,"
                + " customer_id, asset_id, assigned_employee_id,"
                + " estimate_id, status, received_at, completed_at,"
                + " deleted_at) VALUES (?, ?, ?, ?, ?, ?, ?, NOW(6),"
                + " " + (completed ? "NOW(6)" : "NULL") + ","
                + (deleted ? "NOW(6)" : "NULL") + ")",
                number, shopId, custId, asset, emp, est, status);
    }

    static void labor(Connection c, long wo, int line, double hours,
            String rate, int taxable, int warranty) throws Exception {
        EngineDb.exec(c,
                "INSERT INTO work_order_labor (work_order_id, line_number,"
                + " description, estimated_hours, hourly_rate, taxable,"
                + " warranty) VALUES (?, ?, 'test labor', ?, ?, ?, ?)",
                wo, line, BigDecimal.valueOf(hours), new BigDecimal(rate),
                taxable, warranty);
    }

    static void part(Connection c, long wo, int line, int qty,
            String price, String core, String haz, String fet,
            int warranty) throws Exception {
        EngineDb.exec(c,
                "INSERT INTO work_order_parts (work_order_id, line_number,"
                + " description, quantity, unit_price, core_charge,"
                + " hazardous_charge, federal_excise_tax, taxable,"
                + " warranty) VALUES (?, ?, 'test part', ?, ?, ?, ?, ?,"
                + " 1, ?)",
                wo, line, qty, new BigDecimal(price),
                new BigDecimal(core), new BigDecimal(haz),
                new BigDecimal(fet), warranty);
    }

    static void sublet(Connection c, long wo, int line, String cost,
            String sale) throws Exception {
        EngineDb.exec(c,
                "INSERT INTO work_order_sublets (work_order_id,"
                + " line_number, description, cost, sale_price, taxable)"
                + " VALUES (?, ?, 'test sublet', ?, ?, 1)",
                wo, line, new BigDecimal(cost), new BigDecimal(sale));
    }

    static void estLine(Connection c, long est, int line, String kind,
            String desc, int qty, String price) throws Exception {
        EngineDb.exec(c,
                "INSERT INTO estimate_lines (estimate_id, line_number,"
                + " line_kind, description, quantity, unit_price, taxable)"
                + " VALUES (?, ?, ?, ?, ?, ?, 1)",
                est, line, kind, desc, qty, new BigDecimal(price));
    }

    static long insertInvoice(Connection c, String number, long wo,
            String subtotal, String tax, String total) throws Exception {
        return EngineDb.insertReturnKey(c,
                "INSERT INTO invoices (shop_id, customer_id, work_order_id,"
                + " invoice_number, status, issued_on, subtotal, tax_amount,"
                + " total_amount) VALUES (?, ?, ?, ?, 'issued', CURDATE(),"
                + " ?, ?, ?)",
                shopId, customerId, wo, number, new BigDecimal(subtotal),
                new BigDecimal(tax), new BigDecimal(total));
    }

    static void invLine(Connection c, long inv, int line, String kind,
            String desc, int qty, String price, String lineTotal)
            throws Exception {
        EngineDb.exec(c,
                "INSERT INTO invoice_lines (invoice_id, line_number,"
                + " line_kind, description, quantity, unit_price,"
                + " line_subtotal, tax_amount, line_total)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?)",
                inv, line, kind, desc, qty, new BigDecimal(price),
                new BigDecimal(lineTotal), new BigDecimal(lineTotal));
    }

    // ---- test helpers ----

    static ReportService.ReportParams all() {
        return new ReportService.ReportParams(null, null, Map.of(),
                0, 100, "", "asc");
    }

    static ReportService.ReportParams filters(Map<String, Object> f) {
        return new ReportService.ReportParams(null, null, f, 0, 100,
                "", "asc");
    }

    static BigDecimal money(String v) {
        return new BigDecimal(v);
    }

    static void assertMoney(String expected, Object actual, String what) {
        assertNotNull(actual, what + " is null");
        assertEquals(0, money(expected).compareTo(
                        (BigDecimal) actual),
                what + ": expected " + expected + " got " + actual);
    }

    static Map<String, Object> rowBy(ReportService.ReportResult r,
            String key, String value) {
        for (Map<String, Object> row : r.rows()) {
            if (value.equals(String.valueOf(row.get(key)))) return row;
        }
        throw new AssertionError("no row with " + key + "=" + value
                + " in " + r.rows());
    }

    // ---- tests ----

    @Test
    void woAllOpenListsActiveOnlyWithTotals() {
        var r = woAllOpen.execute(all());
        assertEquals(2, r.totalCount(), "open WOs: TOPEN + TESTLINK");
        assertNotNull(rowBy(r, "woNumber", "TOPEN-" + SUFFIX));
        assertNotNull(rowBy(r, "woNumber", "TESTLINK-" + SUFFIX));
        // WO1: labor 340.00, parts 115.01, sublet 150.00 => 605.01
        var open = rowBy(r, "woNumber", "TOPEN-" + SUFFIX);
        assertMoney("340.00", open.get("laborTotal"), "open labor");
        assertMoney("115.01", open.get("partsTotal"), "open parts");
        assertMoney("150.00", open.get("subletTotal"), "open sublet");
        assertMoney("605.01", open.get("grandTotal"), "open grand");
        assertMoney("605.01", r.totals().get("grandTotal"),
                "open dataset grand");
    }

    @Test
    void woInvoiceBilledAmountsByLineKind() {
        var r = woInvoice.execute(all());
        assertEquals(2, r.totalCount(), "INV2 + INV3");
        var inv2 = rowBy(r, "woNumber", "TINV-" + SUFFIX);
        assertMoney("200.00", inv2.get("laborTotal"), "inv2 labor");
        assertMoney("62.02", inv2.get("partsTotal"), "inv2 parts");
        assertMoney("75.00", inv2.get("subletTotal"), "inv2 sublet");
        assertMoney("337.02", inv2.get("subtotal"), "inv2 subtotal");
        assertMoney("26.96", inv2.get("taxTotal"), "inv2 tax");
        assertMoney("363.98", inv2.get("grandTotal"), "inv2 grand");
        // dataset totals: 290.00 / 62.02 / 75.00 / 427.02 / 26.96 / 453.98
        assertMoney("290.00", r.totals().get("laborTotal"), "inv labor");
        assertMoney("453.98", r.totals().get("grandTotal"), "inv grand");
    }

    @Test
    void woInvoiceTemplateFilterPassesThrough() {
        var r = woInvoice.execute(filters(Map.of("template", "Florida")));
        assertEquals("Florida", r.metadata().get("template"));
    }

    @Test
    void woInvoiceClosedOnlyClosedStatus() {
        var r = woInvoiceClosed.execute(all());
        assertEquals(1, r.totalCount(), "only WO3 is closed");
        var row = rowBy(r, "woNumber", "TCLOSED-" + SUFFIX);
        assertMoney("90.00", row.get("grandTotal"), "closed grand");
    }

    @Test
    void woInvoiceNhExcludesHazardousCharge() {
        var r = woInvoiceNh.execute(all());
        var inv2 = rowBy(r, "woNumber", "TINV-" + SUFFIX);
        // parts without haz: 60.02 (haz 2.00 excluded)
        assertMoney("60.02", inv2.get("partsTotalNoHaz"), "nh parts");
        assertMoney("335.02", inv2.get("grandTotalNoHaz"), "nh grand");
        assertMoney("425.02", r.totals().get("grandTotalNoHaz"),
                "nh dataset grand");
    }

    @Test
    void woEstimateAndQeEstimateLineBreakdown() {
        for (ReportFamily f : List.of(woEstimate, qeEstimate)) {
            var r = f.execute(all());
            assertEquals(1, r.totalCount(), f.reportId() + " count");
            var row = rowBy(r, "estimateNumber", "TEST-" + SUFFIX);
            assertMoney("120.00", row.get("laborTotal"),
                    f.reportId() + " labor");
            assertMoney("31.00", row.get("partsTotal"),
                    f.reportId() + " parts");
            // 120 + 31 - 10 discount = 141.00
            assertMoney("141.00", row.get("estimateTotal"),
                    f.reportId() + " total");
            assertMoney("141.00", r.totals().get("estimateTotal"),
                    f.reportId() + " dataset total");
        }
    }

    @Test
    void woDeletedShowsSoftDeletedOnly() {
        var r = woDeletedReport.execute(all());
        assertEquals(1, r.totalCount(), "only WO4 deleted");
        var row = rowBy(r, "woNumber", "TDEL-" + SUFFIX);
        assertNotNull(row.get("deletedAt"));
        assertNull(row.get("auditDeletedAt"),
                "no audit delete event for direct-insert fixture");
    }

    @Test
    void finishedJobsCompletedInvoicedClosedWithTotals() {
        var r = finishedJobs.execute(all());
        assertEquals(2, r.totalCount(), "WO2 invoiced + WO3 closed");
        // labor 200+90=290, parts 62.02, sublet 75 => 427.02
        assertMoney("290.00", r.totals().get("laborTotal"), "fj labor");
        assertMoney("62.02", r.totals().get("partsTotal"), "fj parts");
        assertMoney("427.02", r.totals().get("grandTotal"), "fj grand");
        // customer variant: filter to the fixture customer
        var byCustomer = finishedJobs.execute(filters(Map.of(
                "customerId", String.valueOf(customerId))));
        assertEquals(2, byCustomer.totalCount());
    }

    @Test
    void invoiceSummaryHeaderAmountsAndLineCounts() {
        var r = invoiceSummary.execute(all());
        assertEquals(2, r.totalCount());
        assertEquals(4, ((Number) r.totals().get("lineCount")).intValue(),
                "3 + 1 lines");
        assertMoney("427.02", r.totals().get("subtotal"), "is subtotal");
        assertMoney("26.96", r.totals().get("taxTotal"), "is tax");
        assertMoney("453.98", r.totals().get("grandTotal"), "is grand");
    }

    @Test
    void woClosedBalanceInvoiceMinusPayments() {
        var r = woClosedBalance.execute(all());
        assertEquals(1, r.totalCount(), "only WO3 closed");
        var row = rowBy(r, "woNumber", "TCLOSED-" + SUFFIX);
        assertMoney("90.00", row.get("invoiceTotal"), "cb invoice");
        assertMoney("50.00", row.get("paidAmount"), "cb paid");
        assertMoney("40.00", row.get("balance"), "cb balance");
        assertMoney("40.00", r.totals().get("balance"), "cb dataset");
        // balanceOnly filter keeps the same row (balance != 0)
        var only = woClosedBalance.execute(filters(
                Map.of("balanceOnly", "true")));
        assertEquals(1, only.totalCount());
    }

    @Test
    void roTotalsDateRangeAndWriterFilter() {
        var r = roTotals.execute(all());
        // WO1, WO2, WO3, WO5 (WO4 deleted excluded)
        assertEquals(4, r.totalCount());
        assertMoney("1032.03", r.totals().get("grandTotal"),
                "ro grand 605.01+337.02+90+0");
        var byWriter = roTotals.execute(filters(Map.of(
                "writerId", String.valueOf(emp1Id))));
        assertEquals(2, byWriter.totalCount(), "WO1 + WO2");
        // date range in the future excludes everything (DB-relative:
        // fixtures use DB NOW(), so the boundary must be DB-relative too)
        var future = new ReportService.ReportParams(
                TestEnv.dbToday().plusDays(1), null, Map.of(), 0, 100,
                "", "asc");
        assertEquals(0, roTotals.execute(future).totalCount());
    }

    @Test
    void serviceWriterGroupsByWriter() {
        var r = serviceWriter.execute(all());
        assertEquals(2, r.totalCount(), "W One + W Two");
        var one = rowBy(r, "writer", "W One");
        assertEquals(2, ((Number) one.get("woCount")).intValue());
        assertMoney("540.00", one.get("laborTotal"), "writer1 labor");
        // dataset: 4 WOs, labor 340+200+90 = 630.00
        assertEquals(4, ((Number) r.totals().get("woCount")).intValue());
        assertMoney("630.00", r.totals().get("laborTotal"),
                "writer dataset labor");
    }

    @Test
    void subletDetailOneRowPerSubletLine() {
        var r = subletDetail.execute(all());
        assertEquals(2, r.totalCount(), "WO1 + WO2 sublets");
        assertMoney("225.00", r.totals().get("salePrice"), "sublet total");
        assertMoney("150.00", r.totals().get("cost"), "sublet cost total");
    }

    @Test
    void warrantyUnionOfFlaggedLinesWithKindFilter() {
        var r = warranty.execute(all());
        assertEquals(2, r.totalCount(), "1 labor + 1 parts warranty line");
        assertMoney("145.01", r.totals().get("amount"),
                "warranty 40.00 + 105.01");
        var laborOnly = warranty.execute(filters(Map.of("kind", "labor")));
        assertEquals(1, laborOnly.totalCount());
        assertMoney("40.00", laborOnly.rows().get(0).get("amount"),
                "warranty labor amount");
        var partsOnly = warranty.execute(filters(Map.of("kind", "parts")));
        assertEquals(1, partsOnly.totalCount());
        assertMoney("105.01", partsOnly.rows().get(0).get("amount"),
                "warranty parts amount");
    }

    @Test
    void woEstRevisionsLinksEstimateToWo() {
        var r = woEstRevisions.execute(all());
        assertEquals(1, r.totalCount(), "EST1 -> TESTLINK WO");
        var row = rowBy(r, "estimateNumber", "TEST-" + SUFFIX);
        assertEquals("TESTLINK-" + SUFFIX, row.get("woNumber"));
        assertEquals(0, ((Number) row.get("revisionCount")).intValue());
    }

    @Test
    void woSubletFamilyOnlyWosWithSublets() {
        var r = woSubletFamily.execute(all());
        assertEquals(2, r.totalCount(), "WO1 + WO2");
        assertMoney("225.00", r.totals().get("subletTotal"),
                "sl sublet");
        assertMoney("942.03", r.totals().get("grandTotal"),
                "sl grand 605.01+337.02");
        var byVendor = woSubletFamily.execute(filters(
                Map.of("vendorId", "not-a-number")));
        assertEquals(2, byVendor.totalCount(),
                "non-numeric vendor filter ignored");
    }

    @Test
    void tireDepotHoursAndCountsPerWo() {
        var r = tireDepot.execute(all());
        assertEquals(4, r.totalCount(), "WO1 WO2 WO3 WO5");
        // hours: 4.25 (WO1) + 2 (WO2) + 1 (WO3) = 7.25
        assertMoney("7.25", r.totals().get("laborHours"), "td hours");
        assertEquals(3, ((Number) r.totals().get("partCount")).intValue(),
                "td part count 2+1");
        var withTemplate = tireDepot.execute(filters(
                Map.of("template", "TireDepot", "section", "labor")));
        assertEquals("TireDepot", withTemplate.metadata().get("template"));
    }

    @Test
    void qeSubsListEstimateLinesByKind() {
        var labor = qeLaborSub.execute(all());
        assertEquals(1, labor.totalCount());
        assertMoney("120.00", labor.totals().get("amount"), "qe labor amt");
        var parts = qePartsSub.execute(all());
        assertEquals(1, parts.totalCount());
        assertMoney("31.00", parts.totals().get("amount"), "qe parts amt");
    }

    @Test
    void rennWorksheetMechanicHoursAndTotals() {
        var r = rennWorksheet.execute(all());
        assertEquals(4, r.totalCount());
        assertMoney("7.25", r.totals().get("laborHours"), "rw hours");
        assertMoney("1032.03", r.totals().get("grandTotal"), "rw grand");
        var byMechanic = rennWorksheet.execute(filters(Map.of(
                "mechanicId", String.valueOf(emp2Id))));
        assertEquals(2, byMechanic.totalCount(), "WO3 + WO5");
    }

    @Test
    void shopIsolationOtherShopWoAbsent() {
        var r = woAllOpen.execute(all());
        for (Map<String, Object> row : r.rows()) {
            assertTrue(!String.valueOf(row.get("woNumber"))
                    .startsWith("TOTHER-"),
                    "other shop WO leaked into report");
        }
        assertTrue(otherShopId != shopId, "sanity: distinct test shops");
    }


    @Test
    void allWoFamiliesRegisteredAndCoverLegacyMatrix() {
        List<ReportFamily> families = List.of(
                woInvoice, woInvoiceClosed, woInvoiceNh, woEstimate,
                qeEstimate, woAllOpen, woDeletedReport, finishedJobs,
                invoiceSummary, woClosedBalance, roTotals, serviceWriter,
                subletDetail, warranty, woEstRevisions, woSubletFamily,
                tireDepot, qeLaborSub, qePartsSub, rennWorksheet);
        assertEquals(20, families.size());
        List<String> legacy = new ArrayList<>();
        for (ReportFamily f : families) {
            assertEquals("WO", f.category(), f.reportId() + " category");
            assertTrue(f.reportId().length() > 0);
            assertTrue(f.columns().size() > 0);
            legacy.addAll(f.legacyReportNames());
        }
        // 80 WO-category matrix rows + 3 Labor-Employee-category names in
        // the same legacy Rennsport worksheet family (rptRennMech*).
        assertEquals(83, legacy.size(),
                "legacy objects consolidated across WO families");
        assertEquals(83, new java.util.HashSet<>(legacy).size(),
                "no duplicate legacy names across families");
        // spot-check the consolidation anchors
        for (String name : List.of("rptAllOpenWorkOrders",
                "rptFinishedJobsTotals", "rptDeletedWorkOrders",
                "rptInvoiceSummary", "FloridaClosed", "Santa Ana Diesel",
                "FloridaQE", "Tire Depot Parts QE", "rptRennMechWorkSheet",
                "rptWOSLVehicle", "rptWONHSParts", "rptWOClosedBalance",
                "rptServiceWriter", "rptSubletDetail", "rptWarrantyParts",
                "rptWOEstimateRevisionsSub", "rptQELaborSubCustom")) {
            assertTrue(legacy.contains(name), "missing legacy: " + name);
        }
    }

    @AfterAll
    static void closeFixtures() throws Exception {
        TestEnv.closeAll(env, otherEnv);
        // Global fixtures the static seed planted (fx-fix-fixture-hygiene).
        try (Connection c = DS.getConnection()) {
            EngineDb.exec(c, "DELETE FROM asset_customer_links"
                    + " WHERE asset_id = ?", assetId);
            EngineDb.exec(c, "DELETE FROM assets WHERE asset_id = ?",
                    assetId);
            EngineDb.exec(c, "DELETE FROM employees WHERE employee_id"
                    + " IN (?, ?)", emp1Id, emp2Id);
        }
    }
}

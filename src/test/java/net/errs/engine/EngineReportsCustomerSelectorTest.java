package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.errs.common.web.ShopContext;
import net.errs.internal.reports.ReportService;
import net.errs.internal.reports.customers.CustomerReportSelectorService;
import net.errs.internal.reports.customers.CustomerReportSelectorService.Criteria;
import net.errs.internal.reports.customers.CustomerReportSelectorService.DataFile;
import net.errs.internal.reports.customers.CustomerReportSelectorService.Output;
import net.errs.internal.reports.customers.CustomerReportSelectorService.Target;
import net.errs.internal.reports.customers.CustomerSourceReport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

/**
 * Legacy frmCustomerReports 1-1 remake (kb/16): the Customer Reports
 * selector dialog. Seven criteria stage the customer population
 * (legacy tblTempCustomerReports feed) and five outputs format it.
 *
 * <p>Proven against the disposable shop fixture set: the seen/notseen
 * windows mirror cust-targeting (shop-scoped last service — a
 * second-shop-only WO must not count as service here), new-cust uses
 * the customer-since window, source/type are exact equality on the
 * migrated columns, and the data-file serializations follow the legacy
 * cboFileType value list. Dispatch mapping is pure: Preview/Print
 * carry the criteria into the mapped family, the population outputs
 * carry the criteria themselves.
 */
class EngineReportsCustomerSelectorTest {

    private final TestEnv.Env env = TestEnv.newEnv();
    private final javax.sql.DataSource ds = TestEnv.dataSource();
    private final ShopContext shop =
            new ShopContext(ds, env.handles().shopId());
    private final EngineHolder engines = new EngineHolder(
            ds, shop, new StandardEnvironment(), "ALLOW", "ON_GROSS");
    private final ReportService reports = new ReportService(engines);
    private final CustomerReportSelectorService selector =
            new CustomerReportSelectorService(engines);

    private final String suffix =
            UUID.randomUUID().toString().substring(0, 8);
    private long shop2Id;
    private LocalDate dbToday;
    private LocalDate from;
    private LocalDate to;
    private long cSel;
    private long cOld;
    private long cS2;
    private long cNew;
    private long cNewOld;
    private long cSrc;
    private long cSrc2;
    private String srcValue;
    private String typeValue;

    @BeforeEach
    void seed() throws Exception {
        try (Connection c = ds.getConnection()) {
            dbToday = EngineDb.querySingle(c, "SELECT CURDATE()",
                    rs -> ((java.sql.Date) rs.getObject(1)).toLocalDate());
            from = dbToday.minusDays(30);
            to = dbToday;
            srcValue = "TESTSRC-" + suffix;
            typeValue = "TESTTYPE-" + suffix;

            shop2Id = TestEnv.insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES (?, 'USD')", "TEST SHOP2 " + suffix);

            cSel = customer(c, "TEST CSEL-" + suffix, null, null);
            cOld = customer(c, "TEST COLD-" + suffix, null, null);
            cS2 = customer(c, "TEST CS2-" + suffix, null, null);
            // cNew/cNewOld acquisitions sit in the PAST: the new-cust
            // window below is a frozen historical window, so the
            // fixtures — not the ambient pool's recent created_at
            // fallback (customers has no shop_id; QA-2) — decide the
            // staged set, keeping the test fixture-safe at any
            // ambient pool size.
            cNew = customer(c, "TEST CNEW-" + suffix,
                    dbToday.minusDays(50), null);
            cNewOld = customer(c, "TEST CNOLD-" + suffix,
                    dbToday.minusDays(100), null);
            cSrc = customer(c, "TEST CSRC-" + suffix, null, srcValue);
            cSrc2 = customer(c, "TEST CSRC2-" + suffix, null, srcValue);
            // cSrc carries the only row of typeValue; cSrc2 shares the
            // source but not the type (filter independence).
            EngineDb.exec(c, "UPDATE customers SET customer_type = ?"
                    + " WHERE customer_id = ?", typeValue, cSrc);
            EngineDb.exec(c, "UPDATE customers SET customer_type = ?"
                    + " WHERE customer_id = ?", "TESTTYPE2-" + suffix,
                    cSrc2);

            // cSel served today in the running shop.
            TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at)"
                    + " VALUES (?, ?, ?, 'completed', NOW())",
                    "TSEL-" + suffix, env.handles().shopId(), cSel);
            // cOld last served 200 days ago (outside the window).
            TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at, created_at)"
                    + " VALUES (?, ?, ?, 'completed', NOW(), ?)",
                    "TOLD-" + suffix, env.handles().shopId(), cOld,
                    java.sql.Date.valueOf(dbToday.minusDays(200)));
            // cS2 served today but ONLY in the second shop — the
            // running shop's last service must stay NULL.
            TestEnv.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status, received_at)"
                    + " VALUES (?, ?, ?, 'completed', NOW())",
                    "TS2-" + suffix, shop2Id, cS2);
        }
    }

    private static long customer(Connection c, String company,
                                 LocalDate since, String source)
            throws Exception {
        return TestEnv.insertReturnKey(c,
                "INSERT INTO customers (customer_kind, company_name,"
                + " customer_since, customer_source)"
                + " VALUES ('business', ?, ?, ?)",
                company, since == null ? null
                        : java.sql.Date.valueOf(since), source);
    }

    private Set<Long> ids(List<Map<String, Object>> rows) {
        return rows.stream()
                .map(r -> ((Number) r.get("customerId")).longValue())
                .collect(Collectors.toSet());
    }

    @Test
    void seenPopulationMirrorsCustTargetingWindow() {
        List<Map<String, Object>> rows = selector.population(
                new Criteria("seen", from, to, null, null, null));
        Set<Long> ids = ids(rows);
        assertTrue(ids.contains(cSel), "served-in-window customer in");
        assertFalse(ids.contains(cOld), "200-day-old service out");
        assertFalse(ids.contains(cS2),
                "second-shop-only WO is not service here");
        assertFalse(ids.contains(cNew), "never-served customer out");
    }

    @Test
    void notseenPopulationIncludesNeverServed() {
        List<Map<String, Object>> rows = selector.population(
                new Criteria("notseen", from, to, null, null, null));
        Set<Long> ids = ids(rows);
        assertTrue(ids.contains(cOld), "stale service in");
        assertTrue(ids.contains(cS2),
                "second-shop-only WO leaves last service NULL");
        assertTrue(ids.contains(cNew), "never served in");
        assertFalse(ids.contains(cSel), "served-in-window customer out");
    }

    @Test
    void newPopulationUsesCustomerSinceWindow() {
        // Frozen historical window (40-60 days back): only this
        // fixture's customer_since lands in it — the ambient pool's
        // customer_since-NULL rows fall back to created_at (recent,
        // post-import), so a window around "today" would stage the
        // whole global pool and trip the staging cap.
        List<Map<String, Object>> rows = selector.population(
                new Criteria("new", dbToday.minusDays(60),
                        dbToday.minusDays(40), null, null, null));
        Set<Long> ids = ids(rows);
        assertTrue(ids.contains(cNew), "new customer in");
        assertFalse(ids.contains(cNewOld),
                "100-day-old acquisition out");
    }

    @Test
    void sourceAndTypePopulationsAreExactEquality() {
        List<Map<String, Object>> bySource = selector.population(
                new Criteria("source", null, null, null, srcValue, null));
        assertEquals(Set.of(cSrc, cSrc2), ids(bySource));
        assertTrue(bySource.stream().allMatch(
                r -> srcValue.equals(r.get("customerSource"))));

        List<Map<String, Object>> byType = selector.population(
                new Criteria("type", null, null, null, null, typeValue));
        assertEquals(Set.of(cSrc), ids(byType),
                "shared source does not leak into the type filter");
    }

    @Test
    void historyPopulationAcceptsIdOrName() {
        List<Map<String, Object>> byId = selector.population(
                new Criteria("history", null, null,
                        String.valueOf(cSel), null, null));
        assertEquals(Set.of(cSel), ids(byId));
        assertEquals("TEST CSEL-" + suffix,
                byId.get(0).get("companyName"));

        List<Map<String, Object>> byName = selector.population(
                new Criteria("history", null, null,
                        "CSEL-" + suffix, null, null));
        assertEquals(Set.of(cSel), ids(byName));
    }

    @Test
    void completePopulationMatchesSqlGroundTruth() throws Exception {
        long groundTruth;
        try (Connection c = ds.getConnection()) {
            groundTruth = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM customers"
                    + " WHERE deleted_at IS NULL", rs -> rs.getLong(1));
        }
        List<Map<String, Object>> rows = selector.population(
                new Criteria("complete", null, null, null, null, null));
        assertEquals(groundTruth, rows.size(),
                "complete list is the whole (global) customer pool");
    }

    @Test
    void dispatchMapsCriteriaToFamilyRoutes() {
        Target complete = selector.dispatch(
                new Criteria("complete", null, null, null, null, null),
                new Output("preview", null, null, null));
        assertEquals("view", complete.kind());
        assertEquals("customer-list", complete.reportId());

        Target seen = selector.dispatch(
                new Criteria("seen", from, to, null, null, null),
                new Output("print", null, null, null));
        assertEquals("print", seen.kind());
        assertEquals("cust-targeting", seen.reportId());
        assertEquals("within", seen.filters().get("mode"));
        assertEquals(from, seen.from());
        assertEquals(to, seen.to());

        Target notseen = selector.dispatch(
                new Criteria("notseen", from, to, null, null, null),
                new Output("preview", null, null, null));
        assertEquals("notwithin", notseen.filters().get("mode"));

        Target labels = selector.dispatch(
                new Criteria("new", from, to, null, null, null),
                new Output("labels", null, null, null));
        assertEquals("labels", labels.kind());
        assertNull(labels.reportId());
        assertEquals(from, labels.from());

        Target datafile = selector.dispatch(
                new Criteria("seen", from, to, null, null, null),
                new Output("datafile", null, "csv", null));
        assertEquals("datafile", datafile.kind());

        Target source = selector.dispatch(
                new Criteria("source", from, to, null, srcValue, null),
                new Output("preview", null, null, null));
        assertEquals("cust-source", source.reportId());
        assertEquals(srcValue, source.filters().get("source"));
        assertNull(source.from(), "non-Between criteria carry no dates");

        Target type = selector.dispatch(
                new Criteria("type", null, null, null, null, typeValue),
                new Output("preview", null, null, null));
        assertEquals("cust-type", type.reportId());
        assertEquals(typeValue, type.filters().get("type"));

        Target history = selector.dispatch(
                new Criteria("history", from, to, "42", null, null),
                new Output("preview", null, null, null));
        assertEquals("cust-history", history.reportId());
        assertEquals("42", history.filters().get("customerId"));
        assertNull(history.from());
    }

    @Test
    void dialogValidationFailsClosed() {
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Criteria("history", null, null, null,
                        null, null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Criteria("source", null, null, null, null,
                        null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Criteria("type", null, null, null, null,
                        null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Criteria("zzz", null, null, null, null, null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Criteria("seen", to, from, null, null, null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Output("zzz", null, null, null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Output("postcards", "9999", null, null));
        assertThrows(net.errs.engine.ErrsException.Validation.class,
                () -> new Output("datafile", null, "xlsx", null));
    }

    @Test
    void dataFileSerializationsFollowLegacyFileTypes() {
        Criteria srcCriteria = new Criteria("source", null, null,
                null, srcValue, null);

        DataFile csv = selector.dataFile(srcCriteria,
                new Output("datafile", null, "csv", "My List"));
        assertEquals("My_List.csv", csv.fileName());
        assertEquals("text/csv; charset=UTF-8", csv.contentType());
        assertTrue(csv.body().startsWith(
                "CompanyName,CustName,Address,City,State,PostalCode,"
                + "Phone\r\n"));
        assertTrue(csv.body().contains("TEST CSRC-" + suffix));
        assertTrue(csv.body().contains("TEST CSRC2-" + suffix));

        DataFile txt = selector.dataFile(srcCriteria,
                new Output("datafile", null, "txt", null));
        assertEquals("CustomerReports.txt", txt.fileName());
        assertEquals("text/plain; charset=UTF-8", txt.contentType());
        assertTrue(txt.body().contains("\t"));

        DataFile html = selector.dataFile(srcCriteria,
                new Output("datafile", null, "html", null));
        assertEquals("text/html; charset=UTF-8", html.contentType());
        assertTrue(html.body().contains("<table"));

        DataFile word = selector.dataFile(srcCriteria,
                new Output("datafile", null, "word", null));
        assertEquals("application/msword", word.contentType());
        assertTrue(word.fileName().endsWith(".doc"));

        DataFile mismatch = selector.dataFile(srcCriteria,
                new Output("datafile", null, "csv", "report.txt"));
        assertEquals("report.csv", mismatch.fileName(),
                "served extension always matches the file type");

        DataFile unsafe = selector.dataFile(srcCriteria,
                new Output("datafile", null, "csv", "../../etc/passwd"));
        assertEquals("passwd.csv", unsafe.fileName(),
                "path characters are stripped from the File Name");
    }

    @Test
    void dropdownFeedsAndShopIdentity() {
        assertTrue(selector.sourceValues().contains(srcValue));
        assertTrue(selector.typeValues().contains(typeValue));
        Map<String, String> shopId = selector.shopIdentity();
        assertTrue(shopId.get("name") != null
                && !shopId.get("name").isBlank());
    }

    @Test
    void custSourceFamilyHonoursTheDialogSourceFilter() {
        CustomerSourceReport family = new CustomerSourceReport(reports);
        ReportService.ReportResult result = family.execute(
                new ReportService.ReportParams(null, null,
                        Map.of("source", srcValue), 0, 100, "", "asc"));
        assertEquals(1, result.rows().size(),
                "the source pick narrows the breakdown to one group");
        assertEquals(srcValue, result.rows().get(0).get("source"));
        assertEquals(2L, ((Number) result.rows().get(0)
                .get("customerCount")).longValue());
    }

    @AfterEach
    void closeFixtures() {
        // fx-fix-fixture-hygiene: env closure first, then this class's
        // second shop and its seven fixture customers (the WOs for
        // them live in the two shops and are already closed).
        TestEnv.closeAll(env);
        TestEnv.deleteShopFixtures(ds, shop2Id);
        TestEnv.deleteCustomerFixtures(ds, cSel, cOld, cS2, cNew,
                cNewOld, cSrc, cSrc2);
    }
}
package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.engine.EngineHolder;
import net.errs.internal.reports.ReportFamily;
import net.errs.internal.reports.ReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Labor-Employee report families: all 25 legacy reports consolidated
 * into 12 families (kb/12-report-matrix.md). Runs against the
 * disposable DB (shop from errs.shop-id); fixture rows are created and
 * cleaned up inside the test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineReportsLaborTest {

    /** The 11 Labor-Employee family report ids (renn-worksheet lives in
     *  the WO package as a cross-category consolidation — see below). */
    static final List<String> FAMILY_IDS = List.of(
            "comp-labor-wo", "mech-worksheet", "emp-installed-parts",
            "emp-parts-labor", "emp-punches", "emp-summary",
            "labor-custom-sub", "labor-track-detail", "labor-type-list",
            "labor-used-detail", "work-for-day");

    /** All 25 legacy Labor-Employee report names (matrix, 2026-12-10).
     *  The three rptRennMech* names are covered by the cross-category
     *  renn-worksheet family (WO package). */
    static final List<String> LEGACY_NAMES = List.of(
            "rptCompLaborOnWO",
            "rptDougMechWorkSheet", "rptEmpInstalledParts",
            "rptEmpLaborSub", "rptEmployeePunches", "rptEmpPartsandLabor",
            "rptEmpPartsSub", "rptEmpPunchesAll", "rptEmpPunchesEmp",
            "rptEmpSummary", "rptEmpSummarySub",
            "rptLaborSubCustom", "rptLaborSubCustomTotal",
            "rptLaborTrackDet", "rptLaborTypeList", "rptLaborUsedDet",
            "rptMechWorkSheet", "rptMechWorkSheetLabor",
            "rptMechWorkSheetPartsLabor", "rptMechWorkSheetPartsPriceNo",
            "rptRennMechLabor", "rptRennMechParts", "rptRennMechWorkSheet",
            "rptWorkForDayLabor", "rptWorkForTheDay");

    /** The 3 renn names consolidated into the WO-category renn-worksheet. */
    static final List<String> RENN_LEGACY_NAMES = List.of(
            "rptRennMechLabor", "rptRennMechParts", "rptRennMechWorkSheet");

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    EngineHolder engines;
    @Autowired
    DataSource ds;
    @Autowired
    List<ReportFamily> allFamilies;

    private List<ReportFamily> laborFamilies() {
        return allFamilies.stream()
                .filter(f -> f.category().equals("Labor-Employee"))
                .toList();
    }

    @Test
    void allTwentyFiveLegacyReportsCovered() {
        List<ReportFamily> families = laborFamilies();
        assertEquals(FAMILY_IDS.size(), families.size(),
                "labor family count");
        List<String> ids = families.stream().map(ReportFamily::reportId)
                .toList();
        assertEquals(FAMILY_IDS.stream().sorted().toList(),
                ids.stream().sorted().toList(), "labor family ids");

        List<String> legacy = families.stream()
                .flatMap(f -> f.legacyReportNames().stream())
                .toList();
        List<String> nonRenn = LEGACY_NAMES.stream()
                .filter(n -> !RENN_LEGACY_NAMES.contains(n))
                .sorted().toList();
        assertEquals(nonRenn, legacy.stream().sorted().toList(),
                "labor legacy coverage (22 names, no duplicates)");

        // The 3 rptRennMech* names are covered by the cross-category
        // renn-worksheet family (WO package, consolidates 10 objects).
        ReportFamily renn = allFamilies.stream()
                .filter(f -> f.reportId().equals("renn-worksheet"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "renn-worksheet family missing"));
        assertTrue(renn.legacyReportNames().containsAll(RENN_LEGACY_NAMES),
                "renn-worksheet covers the 3 renn labor names");
    }

    @Test
    void apiExecutesAllFamilies() throws Exception {
        for (String id : FAMILY_IDS) {
            MvcResult res = mvc.perform(
                    get("/api/v1/reports/" + id)
                            .param("page", "0").param("size", "5"))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode body = mapper.readTree(
                    res.getResponse().getContentAsString());
            assertTrue(body.has("rows"), id + " rows");
            assertTrue(body.has("totalCount"), id + " totalCount");
        }
    }

    @Test
    void historicalPopulationReturnsRows() throws Exception {
        // Shop 363 (snap20 import) has labor lines, labor codes,
        // employees and parts: these families must return rows.
        for (String id : List.of("comp-labor-wo", "emp-installed-parts",
                "emp-parts-labor", "emp-summary", "labor-custom-sub",
                "labor-type-list", "labor-used-detail",
                "labor-track-detail", "mech-worksheet")) {
            MvcResult res = mvc.perform(
                    get("/api/v1/reports/" + id)
                            .param("page", "0").param("size", "5"))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode body = mapper.readTree(
                    res.getResponse().getContentAsString());
            assertTrue(body.get("totalCount").asLong() > 0,
                    id + " expected rows from historical population");
        }
    }

    @Test
    void monetaryPrecisionOnCompLabor() throws Exception {
        ReportFamily family = laborFamilies().stream()
                .filter(f -> f.reportId().equals("comp-labor-wo"))
                .findFirst().orElseThrow();
        ReportService.ReportResult result = family.execute(
                new ReportService.ReportParams(null, null, Map.of(),
                        0, 20, "", "asc"));
        assertTrue(result.totalCount() > 0);
        for (Map<String, Object> row : result.rows()) {
            BigDecimal amount = (BigDecimal) row.get("laborAmount");
            assertEquals(2, amount.scale(), "laborAmount scale 2");
        }
        BigDecimal total = (BigDecimal) result.totals().get("laborAmount");
        assertEquals(2, total.scale(), "total scale 2");
    }

    @Test
    void invalidFilterReturns400() throws Exception {
        // LaborFilters.num maps malformed numeric filters to Validation.
        mvc.perform(get("/api/v1/reports/comp-labor-wo")
                .param("employee", "not-a-number"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pageViewsRender() throws Exception {
        for (String id : FAMILY_IDS) {
            mvc.perform(get("/reports/view/" + id))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void punchAndWorksheetFixtures() throws Exception {
        // Fixture: customer + employee via API, WO + labor line + time
        // entries via JDBC (disposable DB rows are allowed).
        MvcResult cust = mvc.perform(post("/api/v1/customers")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "customerKind", "business",
                        "companyName", "RPT LABOR FIXTURE "
                                + System.nanoTime()))))
                .andExpect(status().is(201))
                .andReturn();
        long custId = Long.parseLong(cust.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));

        String empCode = "TESTEMP-" + System.nanoTime();
        MvcResult emp = mvc.perform(post("/api/v1/employees")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "code", empCode, "firstName", "Punch",
                        "lastName", "Fixture", "active", "true"))))
                .andExpect(status().isOk())
                .andReturn();
        long empId = Long.parseLong(emp.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));

        long shopId = engines.engine().config().shopId();
        long woId = 0;
        try (Connection c = ds.getConnection()) {
            woId = EngineDb.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id, status) VALUES (?, ?, ?, 'open')",
                    "RPTFIX-" + System.nanoTime(), shopId, custId);
            EngineDb.exec(c,
                    "INSERT INTO work_order_labor (work_order_id,"
                    + " employee_id, line_number, description,"
                    + " estimated_hours, hourly_rate, taxable, warranty)"
                    + " VALUES (?, ?, 1, 'fixture labor', 2.5, 50, 0, 0)",
                    woId, empId);
            EngineDb.exec(c,
                    "INSERT INTO time_entries (employee_id,"
                    + " work_order_id, entry_kind, started_at, ended_at,"
                    + " notes) VALUES (?, ?, 'labor', ?, ?, 'fixture')",
                    empId, woId,
                    Timestamp.valueOf(LocalDateTime.of(2026, 12, 1,
                            8, 0, 0)),
                    Timestamp.valueOf(LocalDateTime.of(2026, 12, 1,
                            10, 30, 0)));
        }
        try {
            String empFilter = String.valueOf(empId);

            // Punches: one entry, 150 minutes.
            JsonNode punches = executeJson("/api/v1/reports/emp-punches",
                    Map.of("employee", empFilter));
            assertEquals(1, punches.get("rows").size());
            assertEquals(150,
                    punches.get("rows").get(0).get("minutes").asInt());

            // Worksheet: one mechanic x WO row, 2.5 h @ 50 = 125.00.
            JsonNode sheet = executeJson("/api/v1/reports/mech-worksheet",
                    Map.of("employee", empFilter));
            assertEquals(1, sheet.get("rows").size());
            JsonNode row = sheet.get("rows").get(0);
            assertEquals(0, new BigDecimal(row.get("hours").asText())
                    .compareTo(new BigDecimal("2.5")));
            assertEquals(0, new BigDecimal(row.get("laborAmount").asText())
                    .compareTo(new BigDecimal("125")));

            // Work-for-day sees the same fixture. (renn-worksheet is
            // covered by EngineWoReportsTest with WO-side fixtures.)
            JsonNode day = executeJson("/api/v1/reports/work-for-day",
                    Map.of("employee", empFilter,
                            "from", "2026-12-01", "to", "2026-12-01"));
            assertEquals(1, day.get("rows").size());
        } finally {
            try (Connection c = ds.getConnection()) {
                EngineDb.exec(c,
                        "DELETE FROM time_entries WHERE employee_id = ?",
                        empId);
                EngineDb.exec(c,
                        "DELETE FROM work_order_labor WHERE employee_id = ?",
                        empId);
                EngineDb.exec(c,
                        "DELETE FROM work_orders WHERE work_order_id = ?",
                        woId);
                EngineDb.exec(c,
                        "DELETE FROM employees WHERE employee_id = ?",
                        empId);
            }
        }
    }

    private JsonNode executeJson(String url, Map<String, String> params)
            throws Exception {
        var request = get(url);
        for (Map.Entry<String, String> e : params.entrySet()) {
            request.param(e.getKey(), e.getValue());
        }
        MvcResult res = mvc.perform(request)
                .andExpect(status().isOk())
                .andReturn();
        return mapper.readTree(res.getResponse().getContentAsString());
    }
}

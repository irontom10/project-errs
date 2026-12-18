package net.errs.internal.labor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.TestEnv;
import net.errs.engine.TestEnv.Env;
import net.errs.engine.TestEnv.Handles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * frmCOMPartsLabor parity (round-8 wave G): the employee commission
 * summary over the 0023 columns. Legacy semantics (kb corpus):
 * qryEmpComLabor filters "LComp=-1 AND LCompDate Between txtEmpSumFrom
 * And txtEmpSumTo" and the rptCOMLabor footer totals LaborTotal
 * (= round_half_up(LaborRate x EstTime, 2), kb/08 §2.2);
 * qryEmpComParts filters "PComp=-1" ONLY — no date window — and totals
 * currencytozero(Price x Quantity). Attribution is the LINE-LEVEL
 * EmployeeID on both tables. Every fixture is planted per test and
 * deleted in @AfterEach; nothing asserts against ambient data.
 */
class LaborCommissionSummaryTest {

    private Env env;
    private Handles h;
    private DataSource ds;
    private LaborService labor;
    private final List<Long> employees = new ArrayList<>();
    private final List<Long> workOrders = new ArrayList<>();
    private final List<Long> otherShops = new ArrayList<>();

    @BeforeEach
    void setUp() {
        env = TestEnv.newEnv();
        h = env.handles();
        ds = TestEnv.dataSource();
        labor = new LaborService(ds, new ShopContext(ds, h.shopId()));
    }

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection c = ds.getConnection()) {
            for (long wo : workOrders) {
                EngineDb.exec(c, "DELETE FROM work_order_parts"
                        + " WHERE work_order_id = ?", wo);
                EngineDb.exec(c, "DELETE FROM work_order_labor"
                        + " WHERE work_order_id = ?", wo);
            }
            for (long wo : workOrders) {
                EngineDb.exec(c, "DELETE FROM work_orders"
                        + " WHERE work_order_id = ?", wo);
            }
            for (long id : employees) {
                EngineDb.exec(c, "DELETE FROM employees"
                        + " WHERE employee_id = ?", id);
            }
            for (long shop : otherShops) {
                EngineDb.exec(c, "DELETE FROM shops WHERE shop_id = ?",
                        shop);
            }
        }
        TestEnv.closeAll(env);
    }

    // ---- fixtures ---------------------------------------------------------

    private long employee(String code, String first, String last)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            long id = EngineDb.insertReturnKey(c,
                    "INSERT INTO employees (employee_code, first_name,"
                    + " last_name) VALUES (?, ?, ?)", code, first, last);
            employees.add(id);
            return id;
        }
    }

    private long workOrder(String number, long shopId, long customerId)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            long id = EngineDb.insertReturnKey(c,
                    "INSERT INTO work_orders (work_order_number, shop_id,"
                    + " customer_id) VALUES (?, ?, ?)",
                    number, shopId, customerId);
            workOrders.add(id);
            return id;
        }
    }

    private void laborLine(long wo, int line, double hours, String rate,
            long employeeId, boolean lcomp, String lcompDate)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO work_order_labor (work_order_id,"
                    + " line_number, description, estimated_hours,"
                    + " hourly_rate, employee_id, lcomp, lcomp_date)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    wo, line, "comm line " + line,
                    new BigDecimal(String.valueOf(hours)),
                    new BigDecimal(rate), employeeId == 0 ? null
                            : employeeId,
                    lcomp, lcompDate == null ? null
                            : java.sql.Timestamp.valueOf(
                                    lcompDate + " 09:30:00"));
        }
    }

    private void partLine(long wo, int line, String qty, String price,
            long employeeId, boolean pcomp, String pcompDate)
            throws Exception {
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "INSERT INTO work_order_parts (work_order_id,"
                    + " line_number, description, quantity, unit_price,"
                    + " employee_id, pcomp, pcomp_date) VALUES (?, ?, ?,"
                    + " ?, ?, ?, ?, ?)",
                    wo, line, "part line " + line,
                    new BigDecimal(qty), new BigDecimal(price),
                    employeeId == 0 ? null : employeeId,
                    pcomp, pcompDate == null ? null
                            : java.sql.Timestamp.valueOf(
                                    pcompDate + " 00:00:00"));
        }
    }

    // ---- tests -------------------------------------------------------------

    /** Populated window: labor honors the LCompDate Between filter,
     *  parts totals span all periods (qryEmpComParts has no date
     *  predicate), line-level attribution, per-line HALF-UP rounding,
     *  unattributed lines surface, another shop's lines never leak. */
    @Test
    void windowTotalsPartsSpanAndShopIsolation() throws Exception {
        long chief = employee("COMM-1", "Chief", "Sullivan");
        long second = employee("COMM-2", "Second", "Tech");
        long wo = workOrder("COMM-WO-1", h.shopId(), h.customerId());
        // Other shop: commissioned lines that must never leak in.
        try (Connection c = ds.getConnection()) {
            long other = EngineDb.insertReturnKey(c,
                    "INSERT INTO shops (name, currency_code)"
                    + " VALUES ('COMM-OTHER', 'USD')");
            otherShops.add(other);
            long otherWo = workOrder("COMM-WO-OTHER", other,
                    h.customerId());
            laborLine(otherWo, 1, 3.0, "80.00", chief, true,
                    "2026-03-02");
        }
        // Chief: in-window commissioned labor, out-of-window
        // commissioned labor, and a plain (non-commissioned) line.
        laborLine(wo, 1, 2.0, "80.00", chief, true, "2026-03-02");
        laborLine(wo, 2, 1.0, "80.00", chief, true, "2025-01-01");
        laborLine(wo, 3, 1.0, "80.00", chief, false, null);
        // Chief parts: one in-window, one out-of-window (parts span).
        partLine(wo, 1, "2", "9.50", chief, true, "2026-03-02");
        partLine(wo, 2, "1", "100.00", chief, true, "2007-05-07");
        // Second tech: HALF-UP rounding proof (0.125 x 1.00 = 0.125
        // -> 0.13; the engine's per-line ROUND is HALF-UP).
        laborLine(wo, 4, 0.125, "1.00", second, true, "2026-03-02");
        // Unattributed commissioned part line (snap20's only PComp row
        // carries an empty EmployeeID).
        partLine(wo, 3, "1", "72.77", 0, true, "2007-05-07");

        var summary = labor.commissionSummary(
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31),
                null);

        // Chief: 2.0 x 80.00 in-window labor; parts 19.00 + 100.00
        // (the out-of-window part line still counts).
        var chiefRow = summary.rows().stream()
                .filter(r -> "COMM-1".equals(r.employeeCode()))
                .findFirst().orElseThrow();
        assertEquals(1L, chiefRow.laborLines(),
                "only the in-window LComp line counts");
        assertEquals(0, new BigDecimal("160.00")
                .compareTo(chiefRow.laborCommission()));
        assertEquals(2L, chiefRow.partLines(),
                "parts commission totals span all periods");
        assertEquals(0, new BigDecimal("119.00")
                .compareTo(chiefRow.partCommission()));
        // Second tech: HALF-UP per-line rounding.
        var secondRow = summary.rows().stream()
                .filter(r -> "COMM-2".equals(r.employeeCode()))
                .findFirst().orElseThrow();
        assertEquals(0, new BigDecimal("0.13")
                .compareTo(secondRow.laborCommission()),
                "0.125 x 1.00 rounds HALF-UP to 0.13");
        assertEquals(0L, secondRow.partLines());
        // Unattributed line surfaces (legacy record source keeps
        // RIGHT-JOIN rows with a blank employee).
        assertTrue(summary.rows().stream().anyMatch(r ->
                        r.employeeId() == null
                        && "(unattributed)".equals(r.name())),
                "the NULL-employee PComp line surfaces as"
                + " (unattributed)");
        // Grand totals exclude the other shop's 240.00 labor line.
        assertEquals(0, new BigDecimal("160.13")
                .compareTo(summary.laborCommission()),
                "160.00 + 0.13, other shop excluded");
        assertEquals(0, new BigDecimal("191.77")
                .compareTo(summary.partCommission()),
                "119.00 + 72.77");
        // Ordering: named employees before the unattributed row.
        assertTrue(summary.rows().get(summary.rows().size() - 1)
                .employeeId() == null,
                "(unattributed) sorts last");
    }

    /** Empty window / no commissioned lines at all: zero rows, zero
     *  totals (the dev shop has zero historical LComp usage). */
    @Test
    void emptyStateHasNoRowsAndZeroTotals() {
        var summary = labor.commissionSummary(
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31),
                null);
        assertTrue(summary.rows().isEmpty(),
                "no commissioned lines in the window");
        assertEquals(0, BigDecimal.ZERO.compareTo(summary.laborCommission()));
        assertEquals(0, BigDecimal.ZERO.compareTo(summary.partCommission()));
    }

    /** Employee filter (legacy cboEmpSum): narrows to one employee's
     *  commissioned lines. */
    @Test
    void employeeFilterNarrowsToOneEmployee() throws Exception {
        long chief = employee("COMM-3", "Filter", "Chief");
        long second = employee("COMM-4", "Filter", "Second");
        long wo = workOrder("COMM-WO-2", h.shopId(), h.customerId());
        laborLine(wo, 1, 1.0, "50.00", chief, true, "2026-04-01");
        laborLine(wo, 2, 2.0, "50.00", second, true, "2026-04-01");

        var summary = labor.commissionSummary(
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30),
                chief);
        assertEquals(1, summary.rows().size(),
                "cboEmpSum narrows to one employee");
        assertEquals("COMM-3", summary.rows().get(0).employeeCode());
        assertEquals(0, new BigDecimal("50.00")
                .compareTo(summary.rows().get(0).laborCommission()));
    }
}
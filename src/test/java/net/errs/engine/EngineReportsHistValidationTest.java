package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import javax.sql.DataSource;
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
 * HIST totals validation: cross-checks report family outputs against
 * independently computed SQL on the historical population (shop from
 * errs.shop-id, snap20 import). Read-only — no fixture writes.
 *
 * <p>Validated per kb/08 §11: financial statements (GL trial balance),
 * AR balances, inventory valuation, WO totals.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineReportsHistValidationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    EngineHolder engines;
    @Autowired
    DataSource ds;

    private long shopId() {
        return engines.engine().config().shopId();
    }

    private JsonNode api(String url) throws Exception {
        MvcResult res = mvc.perform(get(url))
                .andExpect(status().isOk())
                .andReturn();
        return mapper.readTree(res.getResponse().getContentAsString());
    }

    private BigDecimal sqlOne(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "SQL returned no row: " + sql);
                BigDecimal v = rs.getBigDecimal(1);
                return v == null ? BigDecimal.ZERO : v;
            }
        }
    }

    /** GL trial balance: debit side == credit side == SQL posted JE totals. */
    @Test
    void glTrialBalanceBalancesAgainstHistoricalLedger() throws Exception {
        JsonNode tb = api("/api/v1/reports/gl-trial-balance");
        BigDecimal rowDebit = BigDecimal.ZERO;
        BigDecimal rowCredit = BigDecimal.ZERO;
        for (JsonNode row : tb.get("rows")) {
            rowDebit = rowDebit.add(row.get("debit").decimalValue());
            rowCredit = rowCredit.add(row.get("credit").decimalValue());
        }
        BigDecimal sqlDebit = sqlOne("""
                SELECT ROUND(SUM(jl.debit), 2)
                FROM journal_lines jl
                JOIN journal_entries je
                  ON je.journal_entry_id = jl.journal_entry_id
                WHERE je.shop_id = ? AND je.status = 'posted'
                """, shopId());
        BigDecimal sqlCredit = sqlOne("""
                SELECT ROUND(SUM(jl.credit), 2)
                FROM journal_lines jl
                JOIN journal_entries je
                  ON je.journal_entry_id = jl.journal_entry_id
                WHERE je.shop_id = ? AND je.status = 'posted'
                """, shopId());

        // Historical ledger is balanced (verified at import).
        assertEquals(0, sqlDebit.compareTo(sqlCredit),
                "historical JE debits/credits balance");
        // Report rows sum to the same totals (engine trial balance).
        assertEquals(0, rowDebit.compareTo(sqlDebit),
                "trial balance debit total vs SQL");
        assertEquals(0, rowCredit.compareTo(sqlCredit),
                "trial balance credit total vs SQL");
    }

    /** AR customer list: top-balance row matches SQL charges-payments.
     *  The raw customer-id column is gone (ID-leak fix): resolve the
     *  top customer independently with the same ordering and
     *  cross-check the report row's displayed name and balance. */
    @Test
    void arCustomerListMatchesHistoricalBalances() throws Exception {
        JsonNode ar = api("/api/v1/reports/ar-customer-list");
        JsonNode rows = ar.get("rows");
        assertTrue(rows.size() > 0, "AR list has rows on HIST");
        JsonNode top = rows.get(0);

        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT c.customer_id,
                            TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',
                                COALESCE(c.first_name, ''), ' ',
                                COALESCE(c.last_name, ''))) AS customerName,
                            (SELECT COALESCE(SUM(i.total_amount), 0)
                               FROM invoices i
                              WHERE i.customer_id = c.customer_id
                                AND i.shop_id = ?
                                AND i.status IN ('issued', 'paid'))
                            - (SELECT COALESCE(SUM(cp.amount), 0)
                                 FROM customer_payments cp
                                WHERE cp.customer_id = c.customer_id
                                  AND cp.shop_id = ?) AS balance
                     FROM customers c
                     WHERE c.deleted_at IS NULL
                     ORDER BY balance DESC
                     LIMIT 1""")) {
            ps.setLong(1, shopId());
            ps.setLong(2, shopId());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "SQL finds a top AR customer");
                long customerId = rs.getLong(1);
                assertEquals(top.get("customerName").asText(),
                        rs.getString("customerName"),
                        "top AR row customer name vs SQL");
                assertEquals(0, rs.getBigDecimal("balance")
                        .compareTo(top.get("balance").decimalValue()),
                        "top AR balance vs SQL for customer " + customerId);
            }
        }
    }

    /** Inventory complete list: on-hand matches shop-scoped movement sums. */
    @Test
    void inventoryListMatchesHistoricalMovements() throws Exception {
        // Pick a part with movements in a shop-363 stock location.
        Long partId = null;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT im.part_id FROM inventory_movements im
                     JOIN stock_locations sl
                       ON sl.stock_location_id = im.stock_location_id
                     JOIN parts p ON p.part_id = im.part_id
                     WHERE sl.shop_id = ?
                     GROUP BY im.part_id, p.part_number
                     ORDER BY p.part_number ASC
                     LIMIT 1
                     """)) {
            ps.setLong(1, shopId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    partId = rs.getLong(1);
                }
            }
        }
        assertTrue(partId != null, "HIST has parts with shop movements");

        BigDecimal sqlOnHand = sqlOne("""
                SELECT COALESCE(SUM(im.quantity_change), 0)
                FROM inventory_movements im
                JOIN stock_locations sl
                  ON sl.stock_location_id = im.stock_location_id
                WHERE im.part_id = ? AND sl.shop_id = ?
                """, partId, shopId());

        String partNumber;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT part_number FROM parts WHERE part_id = ?")) {
            ps.setLong(1, partId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "part row exists");
                partNumber = rs.getString(1);
            }
        }

        // Fetch the stock-scoped list and find the part row.
        JsonNode inv = api("/api/v1/reports/inventory-complete-list"
                + "?size=1000");
        boolean found = false;
        for (JsonNode row : inv.get("rows")) {
            if (partNumber.equals(row.get("partNumber").asText())) {
                assertEquals(0, sqlOnHand.compareTo(
                                row.get("onHand").decimalValue()),
                        "on-hand vs movements for " + partNumber);
                found = true;
                break;
            }
        }
        assertTrue(found, "part " + partNumber + " present in report");
    }

    /** WO finished-jobs family: row math matches SQL exactly (HIST). */
    @Test
    void woInvoiceTotalsMatchHistoricalWorkOrders() throws Exception {
        // Pick the OLDEST completed/invoiced/closed WO with labor AND
        // parts lines: engine-test fixtures are always the newest rows,
        // so the oldest completion is guaranteed HIST data. Its
        // completion day pins the report query (fixtures never share
        // that date), keeping the result deterministic regardless of
        // fixture growth (the report clamps size to 1000 and sorts by
        // completedDate DESC — an unpinned query can bury the target).
        Long woId = null;
        String completedDay = null;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT w.work_order_id, w.completed_at
                     FROM work_orders w
                     JOIN work_order_labor wl ON wl.work_order_id
                       = w.work_order_id
                     JOIN work_order_parts wp ON wp.work_order_id
                       = w.work_order_id
                     WHERE w.shop_id = ?
                       AND w.deleted_at IS NULL
                       AND w.completed_at IS NOT NULL
                       AND w.status IN ('completed', 'invoiced', 'closed')
                     ORDER BY w.completed_at ASC
                     LIMIT 1
                     """)) {
            ps.setLong(1, shopId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    woId = rs.getLong(1);
                    completedDay = rs.getDate(2).toString();
                }
            }
        }
        assertTrue(woId != null, "HIST has completed WOs with labor+parts");

        // Exact family math (WoReportSupport.woAmounts):
        // labor = SUM(ROUND(hours*rate,2));
        // parts = SUM(ROUND(qty*price,2)+core+haz+excise);
        // grand = labor+parts+sublet.
        BigDecimal labor = sqlOne("""
                SELECT COALESCE(SUM(ROUND(COALESCE(estimated_hours, 0)
                     * hourly_rate, 2)), 0)
                FROM work_order_labor WHERE work_order_id = ?
                """, woId);
        BigDecimal parts = sqlOne("""
                SELECT COALESCE(SUM(ROUND(quantity * unit_price, 2)
                     + COALESCE(core_charge, 0)
                     + COALESCE(hazardous_charge, 0)
                     + COALESCE(federal_excise_tax, 0)), 0)
                FROM work_order_parts WHERE work_order_id = ?
                """, woId);
        BigDecimal sublet = sqlOne("""
                SELECT COALESCE(SUM(ROUND(sale_price, 2)), 0)
                FROM work_order_sublets WHERE work_order_id = ?
                """, woId);

        String woNumber;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT work_order_number FROM work_orders"
                     + " WHERE work_order_id = ?")) {
            ps.setLong(1, woId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                woNumber = rs.getString(1);
            }
        }
        JsonNode finished = api("/api/v1/reports/finished-jobs?from="
                + completedDay + "&to=" + completedDay + "&size=1000");
        boolean found = false;
        for (JsonNode row : finished.get("rows")) {
            if (woNumber.equals(row.path("woNumber").asText())) {
                assertEquals(0, labor.compareTo(
                                row.path("laborTotal").decimalValue()),
                        "laborTotal for " + woNumber);
                assertEquals(0, parts.compareTo(
                                row.path("partsTotal").decimalValue()),
                        "partsTotal for " + woNumber);
                assertEquals(0, labor.add(parts).add(sublet).compareTo(
                                row.path("grandTotal").decimalValue()),
                        "grandTotal for " + woNumber);
                found = true;
                break;
            }
        }
        assertTrue(found, "WO " + woNumber + " present in finished-jobs");
    }
}
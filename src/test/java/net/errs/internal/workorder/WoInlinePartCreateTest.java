package net.errs.internal.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.customer.CustomerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** fx-wo-inline-part-create: the legacy frmWODetail parts grid combo
 *  (kb/04 frmAddPartinLIst, corpus ~77574; vm/shots
 *  wo-parts-grid-part-dropdown.png) lets the operator type an unknown
 *  part number and quick-create a MINIMAL part (number, description,
 *  price — the mission's field set; the legacy dialog also demanded
 *  group + vendor, recorded as a HANDOFF product decision) without
 *  leaving the work order, then the line is added in the same step.
 *  ERRS shape: the WO detail parts pane keeps the existing type-ahead
 *  (select-existing path, resolver untouched) plus a quick-create form
 *  that POSTs the same endpoint with quickCreate=true; the handler
 *  resolves the number first (existing parts never duplicate) and only
 *  creates a minimal catalog part when the number is unknown — part
 *  and WO line commit in ONE transaction. Fixtures tagged
 *  (WIP-<nanoTime>), self-cleaning; dev-profile MySQL. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WoInlinePartCreateTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    CustomerService customers;
    @Autowired
    WorkOrderViewService view;

    private final List<Long> custIds = new ArrayList<>();
    private final List<Long> woIds = new ArrayList<>();
    private final List<String> partPrefixes = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        for (String pfx : partPrefixes) {
            exec("DELETE pp.* FROM part_prices pp"
                    + " JOIN parts p ON p.part_id = pp.part_id"
                    + " WHERE p.part_number LIKE ?", pfx + "%");
            exec("DELETE wop.* FROM work_order_parts wop"
                    + " JOIN parts p ON p.part_id = wop.part_id"
                    + " WHERE p.part_number LIKE ?", pfx + "%");
            exec("DELETE FROM parts WHERE part_number LIKE ?", pfx + "%");
        }
        for (long wo : woIds) {
            exec("DELETE FROM work_order_parts WHERE work_order_id = ?", wo);
            exec("DELETE FROM work_orders WHERE work_order_id = ?", wo);
        }
        for (long c : custIds) {
            exec("DELETE FROM customers WHERE customer_id = ?", c);
        }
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
             PreparedStatement ps = c.prepareStatement(
                     sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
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

    private long customer(String tag) {
        long id = customers.create(Map.of(
                "customerKind", "business",
                "companyName", "WIP-" + tag + "-" + System.nanoTime()));
        custIds.add(id);
        return id;
    }

    /** An editable (open) WO the line endpoints accept. */
    private long openWo(long custId) throws Exception {
        long wo = insert("INSERT INTO work_orders (work_order_number,"
                + " shop_id, customer_id, status, created_at)"
                + " VALUES (?, 363, ?, 'open', '2026-01-01 08:00:00')",
                "WIP-" + System.nanoTime(), custId);
        woIds.add(wo);
        return wo;
    }

    private Map<String, Object> partRow(String number) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT part_id, description, stock_item,"
                     + " category_id, minimum_quantity, reorder_quantity"
                     + " FROM parts WHERE part_number = ?")) {
            ps.setString(1, number);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("id", rs.getLong(1));
                m.put("desc", rs.getString(2));
                m.put("stock", rs.getBoolean(3));
                m.put("category", rs.getObject(4));
                m.put("min", rs.getBigDecimal(5));
                m.put("reorder", rs.getBigDecimal(6));
                return m;
            }
        }
    }

    private BigDecimal levelAPrice(long partId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT pp.unit_price FROM part_prices pp"
                     + " JOIN price_levels pl"
                     + " ON pl.price_level_id = pp.price_level_id"
                     + " WHERE pp.part_id = ? AND pl.code = 'A'")) {
            ps.setLong(1, partId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    private Map<String, Object> lastLine(long woId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT part_id, description, quantity, unit_price"
                     + " FROM work_order_parts WHERE work_order_id = ?"
                     + " ORDER BY line_number DESC LIMIT 1")) {
            ps.setLong(1, woId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("partId", rs.getObject(1) == null
                        ? null : rs.getLong(1));
                m.put("desc", rs.getString(2));
                m.put("qty", rs.getBigDecimal(3));
                m.put("price", rs.getBigDecimal(4));
                return m;
            }
        }
    }

    @Test
    void quickCreateAddsMinimalPartAndWoLineInOneStep() throws Exception {
        long wo = openWo(customer("QC"));
        String number = "WIP-QC-" + System.nanoTime();
        partPrefixes.add(number);

        mvc.perform(post("/workorders/" + wo + "/parts")
                .param("quickCreate", "true")
                .param("partNumber", number)
                .param("description", "Quick-created fixture part")
                .param("quantity", "2")
                .param("unitPrice", "12.34"))
                .andExpect(status().is3xxRedirection());

        // The minimal part exists: NON-STOCK on purpose (a new part
        // has zero on hand and the form collects none, so the
        // stock default would fail the negative-inventory gate on
        // this very line add — HANDOFF delta), no category, no
        // min/reorder, retail (level A) price.
        Map<String, Object> part = partRow(number);
        assertNotNull(part, "quick-create must write the catalog part");
        assertEquals("Quick-created fixture part", part.get("desc"));
        assertEquals(Boolean.FALSE, part.get("stock"),
                "quick-create parts stay non-stock (HANDOFF delta)");
        assertNull(part.get("category"), "defaults: no category");
        assertNull(part.get("min"), "defaults: no minimum quantity");
        assertNull(part.get("reorder"), "defaults: no reorder quantity");
        BigDecimal retail = levelAPrice(((Number) part.get("id")).longValue());
        assertNotNull(retail, "price lands on retail level A");
        assertEquals(0, new BigDecimal("12.34").compareTo(retail));

        // The WO line points at the new part, same transaction.
        Map<String, Object> line = lastLine(wo);
        assertNotNull(line, "the WO line must be added");
        assertEquals(((Number) part.get("id")).longValue(),
                line.get("partId"), "line must reference the new part");
        assertEquals(0, new BigDecimal("2").compareTo(
                (BigDecimal) line.get("qty")));
        assertEquals(0, new BigDecimal("12.34").compareTo(
                (BigDecimal) line.get("price")));
    }

    @Test
    void quickCreateWithExistingNumberResolvesWithoutDuplicating()
            throws Exception {
        long wo = openWo(customer("QX"));
        String number = "WIP-QX-" + System.nanoTime();
        partPrefixes.add(number);
        long existing = insert("INSERT INTO parts (part_number,"
                + " description, stock_item) VALUES (?, ?, 0)",
                number, "Pre-existing fixture part");

        mvc.perform(post("/workorders/" + wo + "/parts")
                .param("quickCreate", "true")
                .param("partNumber", number)
                .param("description", "Different description")
                .param("quantity", "1")
                .param("unitPrice", "5.00"))
                .andExpect(status().is3xxRedirection());

        // The typed number resolved to the existing part: no second
        // row, original description untouched (select-existing path).
        assertEquals(1, countParts(number),
                "an existing number must never duplicate");
        Map<String, Object> line = lastLine(wo);
        assertNotNull(line);
        assertEquals(existing, line.get("partId"),
                "the line must reference the existing part");
    }

    private int countParts(String number) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM parts WHERE part_number = ?")) {
            ps.setString(1, number);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    @Test
    void regularAddKeepsTheNonStockDescriptionFallback()
            throws Exception {
        // Regression: without quickCreate an unresolvable number stays
        // a non-stock description line and creates NO catalog part.
        long wo = openWo(customer("RS"));
        String number = "WIP-RS-" + System.nanoTime();

        mvc.perform(post("/workorders/" + wo + "/parts")
                .param("partNumber", number)
                .param("description", "Non-stock description line")
                .param("quantity", "1")
                .param("unitPrice", "3.00"))
                .andExpect(status().is3xxRedirection());

        assertEquals(0, countParts(number),
                "the regular add must not create catalog parts");
        Map<String, Object> line = lastLine(wo);
        assertNotNull(line);
        assertNull(line.get("partId"),
                "unresolvable number stays a non-stock line");
    }

    @Test
    void pickerRankContractIsUnchanged() {
        // Regression pin for the fx-wo-inline-part-create lane: the
        // shared picker SQL (partSearchWhere/partSearchRank) keeps the
        // rank contract exact 0 > prefix 1 > number substring 2 >
        // description-only 3 with the part_number tie breaker.
        String run = String.valueOf(System.nanoTime());
        String pfx = "WIPRK" + run;
        try {
            long exact = insert("INSERT INTO parts (part_number,"
                    + " description) VALUES (?, ?)", pfx + "100", "exact");
            long prefix = insert("INSERT INTO parts (part_number,"
                    + " description) VALUES (?, ?)", pfx + "100X", "prefix");
            List<Long> ids = view.partSearch(pfx + "100", 50).stream()
                    .map(r -> ((Number) r.get("id")).longValue()).toList();
            assertTrue(ids.contains(exact) && ids.contains(prefix));
            assertTrue(ids.indexOf(exact) < ids.indexOf(prefix),
                    "exact must outrank prefix (rank 0 before 1)");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            try {
                exec("DELETE FROM parts WHERE part_number LIKE ?",
                        pfx + "%");
            } catch (Exception ignored) {
                // fixture cleanup is best-effort here
            }
        }
    }
}
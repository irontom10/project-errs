package net.errs.internal.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * fx-probe-purchasing-inventory-writes: QA battery over the inventory
 * WRITE path (stock adjustments; QA-OPS covered reads only). Contract:
 * bad input is labelled Validation (HTTP 400) — never Invariant/500,
 * never silent truncation; negative-on-hand under the REJECT policy is
 * 400; happy paths append one compensating movement and return the new
 * on-hand.
 *
 * <p>Defect classes swept: F4 width caps (quantity_change DECIMAL(18,4)
 * via Money.fitWidth, reason -> notes TEXT), F7 FK reference existence
 * (part must exist and be a stock item), F9 garbage number parse
 * (page/API delta strings).
 *
 * <p>Fixtures are planted in shop 363 (dev profile) with unique
 * TEST-prefixed tokens and deleted in {@code @AfterEach}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class InventoryAdjustProbeTest {

    private static final long MISSING_ID = 999999999L;

    @Autowired
    DataSource ds;
    @Autowired
    MockMvc mvc;

    private final String run = "FXI" + Long.toHexString(System.nanoTime());
    private final List<Long> partIds = new ArrayList<>();

    // ---- fixtures --------------------------------------------------

    private long fixturePart(boolean stockItem) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description,"
                     + " stock_item) VALUES (?, ?, ?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "FXI-" + run + "-" + partIds.size());
            ps.setString(2, "FX probe part " + run);
            ps.setBoolean(3, stockItem);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                partIds.add(id);
                return id;
            }
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        try (Connection c = ds.getConnection()) {
            if (!partIds.isEmpty()) {
                // Movements reference parts; delete ledger first.
                exec(c, "DELETE FROM inventory_movements WHERE part_id IN ("
                        + ph(partIds.size()) + ")", partIds.toArray());
                exec(c, "DELETE FROM parts WHERE part_id IN ("
                        + ph(partIds.size()) + ")", partIds.toArray());
            }
        }
    }

    private static void exec(Connection c, String sql, Object... args)
            throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    private static String ph(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    // ---- API helpers ------------------------------------------------

    private int apiAdjust(String body) throws Exception {
        return mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn().getResponse().getStatus();
    }

    // ---- happy paths -------------------------------------------------

    /** H1/H2: API adjust appends one movement and returns the new
     *  on-hand; the page form route redirects after a successful
     *  adjustment. */
    @Test
    void apiAndPageHappyPaths() throws Exception {
        long part = fixturePart(true);

        String json = mvc.perform(post("/api/v1/inventory/adjustments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partId\":" + part
                                + ",\"delta\":\"5\",\"reason\":\"FX count"
                                + " " + run + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.partId").value(part))
                .andExpect(jsonPath("$.newOnHand").value(5))
                .andReturn().getResponse().getContentAsString();
        assertEquals(part, Long.parseLong(json.replaceAll(
                ".*\"partId\":(\\d+).*", "$1")));

        mvc.perform(post("/inventory/adjust")
                        .param("partId", String.valueOf(part))
                        .param("delta", "2")
                        .param("reason", "FX page count"))
                .andExpect(status().is3xxRedirection());
    }

    // ---- F9 / F7: reference + parse ----------------------------------

    /** R1-R6: zero/null/garbage deltas and missing/unknown/non-stock
     *  parts are labelled 400s on both surfaces — never 500. */
    @Test
    void referenceAndParseGuards() throws Exception {
        long part = fixturePart(true);
        long nonStock = fixturePart(false);

        // Zero delta (API + page).
        assertEquals(400, apiAdjust("{\"partId\":" + part
                + ",\"delta\":\"0\"}"),
                "zero delta must be Validation (400)");
        assertEquals(400, mvc.perform(post("/inventory/adjust")
                        .param("partId", String.valueOf(part))
                        .param("delta", "0"))
                .andReturn().getResponse().getStatus(),
                "zero delta on the page route must be 400");

        // Null delta (API).
        assertEquals(400, apiAdjust("{\"partId\":" + part + "}"),
                "null delta must be Validation (400)");

        // Garbage delta (page + API).
        assertEquals(400, mvc.perform(post("/inventory/adjust")
                        .param("partId", String.valueOf(part))
                        .param("delta", "abc"))
                .andReturn().getResponse().getStatus(),
                "garbage delta on the page route must be a labelled 400");
        assertEquals(400, apiAdjust("{\"partId\":" + part
                + ",\"delta\":\"abc\"}"),
                "garbage delta on the API must be 400");

        // Missing partId (API).
        assertEquals(400, apiAdjust("{\"delta\":\"1\"}"),
                "missing partId must be Validation (400)");

        // Garbage partId on the page route (typed binding).
        assertEquals(400, mvc.perform(post("/inventory/adjust")
                        .param("partId", "abc")
                        .param("delta", "1"))
                .andReturn().getResponse().getStatus(),
                "garbage partId must bind to a labelled 400");

        // Nonexistent part (API + page).
        assertEquals(400, apiAdjust("{\"partId\":" + MISSING_ID
                + ",\"delta\":\"1\"}"),
                "nonexistent part must be Validation (400)");
        assertEquals(400, mvc.perform(post("/inventory/adjust")
                        .param("partId", String.valueOf(MISSING_ID))
                        .param("delta", "1"))
                .andReturn().getResponse().getStatus(),
                "nonexistent part on the page route must be 400");

        // Non-stock part.
        assertEquals(400, apiAdjust("{\"partId\":" + nonStock
                + ",\"delta\":\"1\"}"),
                "non-stock part must be Validation (400)");
    }

    /** D1: negative delta on a zero-on-hand part under the REJECT
     *  policy is a labelled 400 (engine policy), never a 500. */
    @Test
    void negativeOnZeroOnHandIsRejected() throws Exception {
        long part = fixturePart(true);
        assertEquals(400, apiAdjust("{\"partId\":" + part
                + ",\"delta\":\"-1\"}"),
                "negative on zero on-hand must be Validation under REJECT");
    }

    // ---- F4: width caps ----------------------------------------------

    /** W1-W4: quantity_change DECIMAL(18,4) overflow is a labelled 400
     *  (Money.fitWidth); exactly-at-width is accepted; reason over the
     *  notes TEXT width is a labelled 400, never a DB Invariant 500. */
    @Test
    void f4WidthCaps() throws Exception {
        long part = fixturePart(true);

        // Overflow: 15 integer digits > decimal(18,4) capacity (14).
        assertEquals(400, apiAdjust("{\"partId\":" + part
                + ",\"delta\":\"100000000000000\"}"),
                "15-integer-digit delta must be Validation 400, not 500");

        // Exactly-at-width accepted (QA-3 contract).
        assertEquals(200, apiAdjust("{\"partId\":" + part
                        + ",\"delta\":\"99999999999999.9999\"}"),
                "exactly-at-width delta must be accepted");

        // reason over the notes TEXT width (65535 bytes) — labelled
        // 400, never a database Invariant.
        assertEquals(400, apiAdjust("{\"partId\":" + part
                        + ",\"delta\":\"1\",\"reason\":\""
                        + "N".repeat(65536) + "\"}"),
                "65536-char reason must be Validation 400, not 500");

        // reason exactly at width accepted.
        assertEquals(200, apiAdjust("{\"partId\":" + part
                        + ",\"delta\":\"1\",\"reason\":\""
                        + "R".repeat(65535) + "\"}"),
                "exactly-65535-char reason must be accepted");

        // The reason cap counts UTF-8 bytes (utf8mb4): 21845 CJK chars
        // are exactly 65535 bytes (accepted); one more is a 400.
        String cjk = "\u6c49".repeat(21845);
        assertEquals(200, apiAdjust("{\"partId\":" + part
                        + ",\"delta\":\"1\",\"reason\":\"" + cjk + "\"}"),
                "65535-byte reason must be accepted");
        assertEquals(400, apiAdjust("{\"partId\":" + part
                        + ",\"delta\":\"1\",\"reason\":\"" + cjk
                        + "\u6c49\"}"),
                "65538-byte reason must be Validation 400, not 500");
    }
}
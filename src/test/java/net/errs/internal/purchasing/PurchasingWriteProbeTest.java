package net.errs.internal.purchasing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * fx-probe-purchasing-inventory-writes: QA battery over the purchasing
 * WRITE paths (QA-OPS covered reads only). Every probe asserts the
 * contract: bad input is {@link ErrsException.Validation} (HTTP 400)
 * with a labelled message — never Invariant/500, never silent
 * truncation/misparse; state violations stay State/Duplicate (409);
 * missing entities stay NotFound (404). Happy paths pin the baseline.
 *
 * <p>Defect classes swept (references/defect-classes.md): F4 width caps
 * (PO number 80, line description 500, notes TEXT, quantity/cost decimal
 * widths), F7 FK reference existence (vendor/part), F9 garbage
 * date/number parse (expected delivery date, quantities, ids).
 *
 * <p>Fixtures are planted in shop 363 (dev profile) with unique
 * TEST-prefixed tokens and deleted in {@code @AfterEach} — the shared
 * disposable DB must not accumulate a fixture backlog.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class PurchasingWriteProbeTest {

    private static final long MISSING_ID = 999999999L;

    @Autowired
    PurchasingService purchasing;
    @Autowired
    DataSource ds;
    @Autowired
    MockMvc mvc;

    /** Unique per test-method instance; fixtures + POs are tracked and
     *  deleted in cleanup so parallel lanes never see residue. */
    private final String run = "FXP" + Long.toHexString(System.nanoTime());
    private final List<Long> partIds = new ArrayList<>();
    private final Map<Long, String> partNumbers = new LinkedHashMap<>();
    private final List<Long> vendorIds = new ArrayList<>();
    private final List<Long> vendorPartIds = new ArrayList<>();
    private final List<Long> poIds = new ArrayList<>();

    // ---- fixtures --------------------------------------------------

    private long fixtureVendor() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vendors (vendor_code, name, active)"
                     + " VALUES (?, ?, TRUE)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "FXV-" + run + "-" + vendorIds.size());
            ps.setString(2, "FX probe vendor " + run);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                vendorIds.add(id);
                return id;
            }
        }
    }

    private long fixturePart() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description,"
                     + " stock_item) VALUES (?, ?, TRUE)",
                     Statement.RETURN_GENERATED_KEYS)) {
            String number = "FXP-" + run + "-" + partIds.size();
            ps.setString(1, number);
            ps.setString(2, "FX probe part " + run);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                partIds.add(id);
                partNumbers.put(id, number);
                return id;
            }
        }
    }

    private long fixtureVendorPart(long vendorId, long partId,
                                   String lastUnitCost) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vendor_parts (vendor_id, part_id,"
                     + " last_unit_cost, updated_at) VALUES (?, ?, ?, NOW(6))",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, vendorId);
            ps.setLong(2, partId);
            ps.setBigDecimal(3, new BigDecimal(lastUnitCost));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                long id = keys.getLong(1);
                vendorPartIds.add(id);
                return id;
            }
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        try (Connection c = ds.getConnection()) {
            if (!partIds.isEmpty()) {
                // Movements (receipts/adjustments) precede their line
                // and part references.
                exec(c, "DELETE FROM inventory_movements WHERE part_id IN ("
                        + ph(partIds.size()) + ")", partIds.toArray());
            }
            if (!poIds.isEmpty()) {
                exec(c, "DELETE FROM purchase_order_lines WHERE"
                        + " purchase_order_id IN (" + ph(poIds.size())
                        + ")", poIds.toArray());
                exec(c, "DELETE FROM purchase_orders WHERE"
                        + " purchase_order_id IN (" + ph(poIds.size())
                        + ")", poIds.toArray());
            }
            if (!vendorPartIds.isEmpty()) {
                exec(c, "DELETE FROM vendor_parts WHERE vendor_part_id IN ("
                        + ph(vendorPartIds.size()) + ")",
                        vendorPartIds.toArray());
            }
            if (!partIds.isEmpty()) {
                exec(c, "DELETE FROM purchase_order_lines WHERE part_id IN ("
                        + ph(partIds.size()) + ")", partIds.toArray());
                exec(c, "DELETE FROM parts WHERE part_id IN ("
                        + ph(partIds.size()) + ")", partIds.toArray());
            }
            if (!vendorIds.isEmpty()) {
                exec(c, "DELETE FROM vendors WHERE vendor_id IN ("
                        + ph(vendorIds.size()) + ")", vendorIds.toArray());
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

    private long poCountForVendor(long vendorId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM purchase_orders WHERE"
                     + " vendor_id = ?")) {
            ps.setLong(1, vendorId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    // ---- API helpers ------------------------------------------------

    /** POST /api/v1/purchasing with an explicit JSON body; returns the
     *  HTTP status and tracks the created PO id (201) for cleanup. */
    private int apiCreate(long vendorId, String poNumber,
                          String partNumber, String description,
                          String quantity, String unitCost,
                          String expectedAt, String notes)
            throws Exception {
        List<String> head = new ArrayList<>();
        if (vendorId > 0) {
            head.add("\"vendorId\":" + vendorId);
        }
        if (poNumber != null) {
            head.add("\"poNumber\":\"" + poNumber + "\"");
        }
        if (expectedAt != null) {
            head.add("\"expectedAt\":\"" + expectedAt + "\"");
        }
        if (notes != null) {
            head.add("\"notes\":\"" + notes + "\"");
        }
        List<String> line = new ArrayList<>();
        if (partNumber != null) {
            line.add("\"partNumber\":\"" + partNumber + "\"");
        }
        if (description != null) {
            line.add("\"description\":\"" + description + "\"");
        }
        if (quantity != null) {
            line.add("\"quantity\":\"" + quantity + "\"");
        }
        if (unitCost != null) {
            line.add("\"unitCost\":\"" + unitCost + "\"");
        }
        String b = "{" + String.join(",", head) + ",\"lines\":[{"
                + String.join(",", line) + "}]}";
        var res = mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(b))
                .andReturn().getResponse();
        if (res.getStatus() == 201) {
            poIds.add(idOf(res.getContentAsString(),
                    "purchaseOrderId"));
        }
        return res.getStatus();
    }

    private long apiCreateOk(long vendorId, String poNumber,
                             String partNumber, String quantity,
                             String unitCost) throws Exception {
        assertEquals(201, apiCreate(vendorId, poNumber, partNumber, null,
                quantity, unitCost, null, null));
        return poIds.get(poIds.size() - 1);
    }

    private static long idOf(String json, String key) {
        return Long.parseLong(json.replaceAll(
                ".*\"" + key + "\":(\\d+).*", "$1"));
    }

    private long firstLineId(long poId) throws Exception {
        String json = mvc.perform(get("/api/v1/purchasing/" + poId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        // The first "id": after "lines": is the line id.
        String lines = json.substring(json.indexOf("\"lines\":"));
        return Long.parseLong(lines.replaceAll(".*\"id\":(\\d+).*", "$1"));
    }

    @SuppressWarnings("unchecked")
    private List<PurchasingService.PoLine> linesOf(long poId) {
        return (List<PurchasingService.PoLine>) purchasing.get(poId)
                .get("lines");
    }

    // ---- happy paths -------------------------------------------------

    /** H1/H16/H17: API create 201 + stored head/lines, duplicate PO
     *  number 409 Duplicate, missing lines 400 Validation. */
    @Test
    void apiCreateHappyPathDuplicateAndMissingLines() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        long po = apiCreateOk(vendor, "FXPO-" + run,
                partNumbers.get(part), "2", "1.50");
        assertTrue(po > 0);
        Map<String, Object> got = purchasing.get(po);
        assertEquals("FXPO-" + run, got.get("number"));
        assertEquals(1, linesOf(po).size());

        // Duplicate PO number for the shop -> 409 (uq_po_number).
        assertEquals(409, apiCreate(vendor, "FXPO-" + run,
                partNumbers.get(part), null, "1", "1.00", null, null),
                "duplicate PO number must be Duplicate (409)");

        // Empty lines array -> 400 Validation.
        assertEquals(400, mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":" + vendor
                                + ",\"poNumber\":\"FXPO-EMPTY-" + run
                                + "\",\"lines\":[]}"))
                .andReturn().getResponse().getStatus(),
                "empty lines array must be Validation (400)");
    }

    /** H2/H3/H4/H5: page create (form) 302, API add-line 201, page
     *  line-delete 302, derived state verified through the service. */
    @Test
    void pageCreateAddLineDeleteLineWorkflow() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String loc = mvc.perform(post("/purchasing")
                        .param("vendorId", String.valueOf(vendor))
                        .param("poNumber", "FXPP-" + run)
                        .param("linePartNumber", partNumbers.get(part))
                        .param("lineQuantity", "3")
                        .param("lineUnitCost", "2.00"))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getHeader("Location");
        long po = Long.parseLong(loc.replaceAll(".*/(\\d+)$", "$1"));
        poIds.add(po);

        // Add a line through the API (returns the line id).
        String json = mvc.perform(post("/api/v1/purchasing/" + po
                        + "/lines")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partNumber\":\""
                                + partNumbers.get(part)
                                + "\",\"quantity\":\"1\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long lineId = idOf(json, "purchaseOrderLineId");
        assertEquals(2, linesOf(po).size());

        // Delete it through the page route.
        mvc.perform(post("/purchasing/" + po + "/lines/" + lineId
                        + "/delete"))
                .andExpect(status().is3xxRedirection());
        assertEquals(1, linesOf(po).size(),
                "the deleted line must be gone");
    }

    /** H6: /calculate refreshes catalog-line unit costs from the PO
     *  vendor's vendor_parts.last_unit_cost (legacy "Calculate Parts
     *  and Payments"; ERRS never mutates vendor costs). */
    @Test
    void calculateRefreshesUnitCostFromVendorPart() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        fixtureVendorPart(vendor, part, "7.77");
        long po = apiCreateOk(vendor, "FXPC-" + run,
                partNumbers.get(part), "1", "1.00");
        assertEquals(0, linesOf(po).get(0).unitCost()
                .compareTo(new BigDecimal("1.00")));

        mvc.perform(post("/purchasing/" + po + "/calculate"))
                .andExpect(status().is3xxRedirection());
        assertEquals(0,
                linesOf(po).get(0).unitCost()
                        .compareTo(new BigDecimal("7.77")),
                "calculate must refresh the line cost from vendor_parts");
    }

    /** H7 + D5: /notes happy path (notes-only save keeps the due
     *  date), garbage date 400, missing PO 404. */
    @Test
    void notesRouteHappyAndGarbageDate() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String json = mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":" + vendor
                                + ",\"poNumber\":\"FXPN-" + run
                                + "\",\"expectedAt\":\"2026-12-31\""
                                + ",\"lines\":[{\"partNumber\":\""
                                + partNumbers.get(part)
                                + "\",\"quantity\":\"1\"}]}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long po = idOf(json, "purchaseOrderId");
        poIds.add(po);

        mvc.perform(post("/purchasing/" + po + "/notes")
                        .param("notes", "FX notes " + run)
                        .param("expectedAt", ""))
                .andExpect(status().is3xxRedirection());
        assertEquals("FX notes " + run, purchasing.get(po).get("notes"));

        // Garbage date -> 400 Validation.
        mvc.perform(post("/purchasing/" + po + "/notes")
                        .param("notes", "x")
                        .param("expectedAt", "not-a-date"))
                .andExpect(status().isBadRequest());
        // Missing PO -> 404 NotFound.
        mvc.perform(post("/purchasing/" + MISSING_ID + "/notes")
                        .param("notes", "x"))
                .andExpect(status().isNotFound());
    }

    /** H8/H11/H12/H13/H14: receipt happy path (partial -> received),
     *  full-line replay 409 Duplicate, over-receipt 400, received-line
     *  delete 409 State, receive on a closed PO 409 State. */
    @Test
    void receiveFlowStates() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);
        long po = apiCreateOk(vendor, "FXPR-" + run, pn, "2", "1.00");
        long lineId = firstLineId(po);

        // Partial receipt.
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + lineId
                                + ",\"quantity\":1}"))
                .andExpect(status().isOk());
        assertEquals("partial", purchasing.get(po).get("status"));

        // Finish the line.
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + lineId
                                + ",\"quantity\":1}"))
                .andExpect(status().isOk());
        assertEquals("received", purchasing.get(po).get("status"));

        // Replay of a fully-received line -> 409 Duplicate, nothing
        // written.
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + lineId
                                + ",\"quantity\":1}"))
                .andExpect(status().isConflict());

        // Delete a received line -> 409 State (movements append-only).
        mvc.perform(delete("/api/v1/purchasing/" + po + "/lines/"
                + lineId))
                .andExpect(status().isConflict());

        // Close a received PO -> 409 State (not open).
        mvc.perform(post("/purchasing/" + po + "/close"))
                .andExpect(status().isConflict());

        // Over-receipt on an open PO -> 400 Validation.
        long po2 = apiCreateOk(vendor, "FXPR2-" + run, pn, "5", "1.00");
        long line2 = firstLineId(po2);
        mvc.perform(post("/api/v1/purchasing/" + po2 + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + line2
                                + ",\"quantity\":6}"))
                .andExpect(status().isBadRequest());

        // Receive on a closed PO -> 409 State.
        long po3 = apiCreateOk(vendor, "FXPR3-" + run, pn, "1", "1.00");
        mvc.perform(post("/api/v1/purchasing/" + po3 + "/close"))
                .andExpect(status().isOk());
        long line3 = firstLineId(po3);
        mvc.perform(post("/api/v1/purchasing/" + po3 + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + line3
                                + ",\"quantity\":1}"))
                .andExpect(status().isConflict());
    }

    /** H9: atomic receive-all (empty body) posts every remaining part
     *  line and flips the PO to received. */
    @Test
    void receiveAllLinesAtomically() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);
        String json = mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":" + vendor
                                + ",\"poNumber\":\"FXPA-" + run
                                + "\",\"lines\":["
                                + "{\"partNumber\":\"" + pn
                                + "\",\"quantity\":\"1\"},"
                                + "{\"partNumber\":\"" + pn
                                + "\",\"quantity\":\"2\"}]}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long po = idOf(json, "purchaseOrderId");
        poIds.add(po);

        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
        assertEquals("received", purchasing.get(po).get("status"));
        for (PurchasingService.PoLine l : linesOf(po)) {
            assertEquals(0, l.remaining().compareTo(BigDecimal.ZERO),
                    "line " + l.id() + " must be fully received");
        }
    }

    /** H15: missing entities surface as 404 NotFound, never 500;
     *  state violations on missing POs stay 404/409. */
    @Test
    void missingEntitiesAreNotFound() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);
        long poA = apiCreateOk(vendor, "FXPM1-" + run, pn, "1", "1.00");
        long poB = apiCreateOk(vendor, "FXPM2-" + run, pn, "1", "1.00");

        // Missing PO on every write route.
        mvc.perform(post("/api/v1/purchasing/" + MISSING_ID + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/purchasing/" + MISSING_ID + "/close"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/purchasing/" + MISSING_ID + "/lines")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"x\","
                                + "\"quantity\":\"1\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/purchasing/" + MISSING_ID
                + "/lines/1"))
                .andExpect(status().isNotFound());

        // Line from another PO -> 404 (requireLine scopes to the PO).
        long lineB = firstLineId(poB);
        mvc.perform(post("/api/v1/purchasing/" + poA + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + lineB
                                + ",\"quantity\":1}"))
                .andExpect(status().isNotFound());

        // Missing line on an open PO -> 404.
        mvc.perform(delete("/api/v1/purchasing/" + poA + "/lines/999999"
                        + "999"))
                .andExpect(status().isNotFound());

        // /calculate on a missing PO is a no-op redirect; the follow-up
        // detail GET is the 404 (documented, not a defect).
        mvc.perform(post("/purchasing/" + MISSING_ID + "/calculate"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/purchasing/" + MISSING_ID))
                .andExpect(status().isNotFound());
    }

    // ---- F7: FK reference existence ----------------------------------

    /** R1-R6: nonexistent/garbage vendor and part references are 400
     *  Validation at the edge (never a raw FK 500); garbage numeric
     *  ids are labelled 400s; rejected probes leave no rows. */
    @Test
    void f7ReferenceExistenceOnCreateAndAddLine() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);

        // Nonexistent vendor -> 400 "vendor not found".
        assertEquals(400, apiCreate(MISSING_ID, "FXF7V-" + run, pn, null,
                "1", "1.00", null, null),
                "nonexistent vendor must be Validation 400");

        // Garbage vendorId -> 400 labelled.
        String garbageVendor = mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":\"abc\",\"poNumber\":\""
                                + "FXF7VG-" + run + "\",\"lines\":[{}]}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertTrue(garbageVendor.contains("vendorId must be numeric"),
                "garbage vendorId must be a labelled 400: "
                        + garbageVendor);

        // Missing vendorId -> 400.
        assertEquals(400, mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"poNumber\":\"FXF7VM-" + run
                                + "\",\"lines\":[{\"partNumber\":\"" + pn
                                + "\",\"quantity\":\"1\"}]}"))
                .andReturn().getResponse().getStatus());

        // Nonexistent partId on create -> 400 (FIXES-FK contract).
        String badPart = mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":" + vendor
                                + ",\"poNumber\":\"FXF7P-" + run
                                + "\",\"lines\":[{\"partId\":"
                                + MISSING_ID
                                + ",\"description\":\"d\","
                                + "\"quantity\":\"1\"}]}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertTrue(badPart.contains("unknown part id"),
                "nonexistent partId must be a labelled 400: " + badPart);

        // Unknown partNumber -> 400.
        String badNumber = mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":" + vendor
                                + ",\"poNumber\":\"FXF7N-" + run
                                + "\",\"lines\":[{\"partNumber\":\"NO-SUCH"
                                + "-PART\",\"quantity\":\"1\"}]}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertTrue(badNumber.contains("unknown part number"),
                "unknown partNumber must be a labelled 400: "
                        + badNumber);

        // Nonexistent partId on add-line -> 400.
        long po = apiCreateOk(vendor, "FXF7A-" + run, pn, "1", "1.00");
        mvc.perform(post("/api/v1/purchasing/" + po + "/lines")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partId\":" + MISSING_ID
                                + ",\"description\":\"d\","
                                + "\"quantity\":\"1\"}"))
                .andExpect(status().isBadRequest());

        // Only the one happy-path create may exist.
        assertEquals(1, poCountForVendor(vendor),
                "rejected F7 probes must not leave POs behind");
    }

    // ---- F4: width caps ----------------------------------------------

    /** W1-W8: over-width free text and numeric overflow are labelled
     *  400s (never Invariant 500, never silent truncation); exactly-at
     *  width stays accepted (QA-3 contract). */
    @Test
    void f4WidthCapsOnEveryFreeTextAndNumericField() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);
        long baseline = poCountForVendor(vendor);

        // PO number: schema varchar(80).
        assertEquals(400, apiCreate(vendor, "X".repeat(81), pn, null,
                "1", "1.00", null, null),
                "81-char PO number must be Validation 400, not 500");
        String exact80 = "Y".repeat(80);
        assertEquals(201, apiCreate(vendor, exact80, pn, null, "1",
                "1.00", null, null),
                "exactly-80-char PO number must be accepted");
        long po80 = poIds.get(poIds.size() - 1);
        assertEquals(exact80, purchasing.get(po80).get("number"),
                "the stored PO number must not be truncated");

        // Line description: schema varchar(500) — over width (create).
        assertEquals(400, apiCreate(vendor, "FXD1-" + run, pn,
                "Z".repeat(501), "1", "1.00", null, null),
                "501-char description must be Validation 400");
        // Exactly 500 accepted, stored in full.
        assertEquals(201, apiCreate(vendor, "FXD2-" + run, pn,
                "W".repeat(500), "1", "1.00", null, null),
                "exactly-500-char description must be accepted");
        long poD = poIds.get(poIds.size() - 1);
        assertEquals("W".repeat(500),
                linesOf(poD).get(0).description(),
                "the stored description must not be truncated");

        // Free-description line (no part) at exactly 500.
        assertEquals(201, apiCreate(vendor, "FXD2B-" + run, null,
                "V".repeat(500), "1", null, null, null),
                "exactly-500-char free description must be accepted");

        // Line description over width on the add-line path.
        long poAdd = apiCreateOk(vendor, "FXD3-" + run, pn, "1", "1.00");
        mvc.perform(post("/api/v1/purchasing/" + poAdd + "/lines")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"" + "U".repeat(501)
                                + "\",\"quantity\":\"1\"}"))
                .andExpect(status().isBadRequest());

        // quantity: decimal(18,4) -> 14 integer digits max.
        assertEquals(400, apiCreate(vendor, "FXQ1-" + run, pn, null,
                "1000000000000000", "1.00", null, null),
                "16-digit quantity must be Validation 400 (decimal 18,4"
                + " overflow), not 500");
        // unitCost: decimal(19,4) -> 15 integer digits max.
        assertEquals(400, apiCreate(vendor, "FXC1-" + run, pn, null,
                "1", "100000000000000000000", null, null),
                "21-digit unit cost must be Validation 400");

        // notes: TEXT (65535 bytes) on create.
        assertEquals(400, apiCreate(vendor, "FXN1-" + run, pn, null,
                "1", "1.00", null, "N".repeat(65536)),
                "65536-char notes must be Validation 400");
        // notes over width on the /notes route.
        long poN = apiCreateOk(vendor, "FXN2-" + run, pn, "1", "1.00");
        mvc.perform(post("/purchasing/" + poN + "/notes")
                        .param("notes", "N".repeat(65536))
                        .param("expectedAt", ""))
                .andExpect(status().isBadRequest());

        // No silent residue: only the accepted creates exist
        // (exact80, FXD2, FXD2B, FXD3, FXN2).
        assertEquals(baseline + 5, poCountForVendor(vendor),
                "rejected width probes must leave no PO rows behind");
    }

    /** W9/W10: the notes TEXT cap counts UTF-8 bytes (utf8mb4), not
     *  characters: 21845 CJK chars are exactly 65535 bytes (accepted);
     *  one more is a labelled 400 — a char-count cap alone would let
     *  the database raise 1406 (Invariant 500). */
    @Test
    void f4TextCapsCountUtf8Bytes() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String cjk = "\u6c49".repeat(21845); // 65535 bytes
        assertEquals(201, apiCreate(vendor, "FXW9-" + run,
                partNumbers.get(part), null, "1", "1.00", null, cjk),
                "65535-byte notes must be accepted");
        assertEquals(400, apiCreate(vendor, "FXW10-" + run,
                partNumbers.get(part), null, "1", "1.00", null,
                cjk + "\u6c49"),
                "65538-byte notes must be Validation 400, not 500");
    }

    // ---- F9: garbage dates and numbers --------------------------------

    /** D1-D10: garbage expectedAt dates, garbage quantities and ids are
     *  labelled 400s — never 500, never a silently misparsed/stored
     *  date. */
    @Test
    void f9GarbageDatesAndNumbers() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);
        long baseline = poCountForVendor(vendor);

        // Garbage date strings on expected delivery.
        String[] bad = {"not-a-date", "2026-13-01", "12/31/2026"};
        for (int i = 0; i < bad.length; i++) {
            assertEquals(400, apiCreate(vendor, "FXE" + i + "-" + run,
                    pn, null, "1", "1.00", bad[i], null),
                    "garbage expectedAt '" + bad[i] + "' must be 400");
        }
        // Lenient rollover date: must be rejected, never silently
        // stored as 2026-03-02.
        assertEquals(400, apiCreate(vendor, "FXE9-" + run, pn, null, "1",
                "1.00", "2026-02-30", null),
                "2026-02-30 must be rejected (rollover is a misparse)");
        // Outside the MySQL DATETIME range (min 1000-01-01): must be a
        // labelled 400, never a DB 1292 Invariant 500.
        assertEquals(400, apiCreate(vendor, "FXEA-" + run, pn, null, "1",
                "1.00", "0001-01-01", null),
                "year-1 expectedAt must be Validation 400, not 500");
        assertEquals(400, apiCreate(vendor, "FXEB-" + run, pn, null, "1",
                "1.00", "9999-12-32", null),
                "day-32 expectedAt must be 400");

        // Garbage quantity / unit cost.
        assertEquals(400, apiCreate(vendor, "FXQG-" + run, pn, null,
                "abc", "1.00", null, null),
                "garbage quantity must be Validation 400");
        assertEquals(400, apiCreate(vendor, "FXQC-" + run, pn, null,
                "1", "abc", null, null),
                "garbage unit cost must be Validation 400");

        // Garbage receive quantity / line id (API surface).
        long po = apiCreateOk(vendor, "FXGR-" + run, pn, "2", "1.00");
        long line = firstLineId(po);
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":" + line
                                + ",\"quantity\":\"abc\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lineId\":\"abc\",\"quantity\":1}"))
                .andExpect(status().isBadRequest());
        // Garbage quantity on the page receive route.
        mvc.perform(post("/purchasing/" + po + "/receive")
                        .param("lineId", String.valueOf(line))
                        .param("quantity", "abc"))
                .andExpect(status().isBadRequest());

        // A non-object line entry -> 400 (API body shape).
        assertEquals(400, mvc.perform(post("/api/v1/purchasing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vendorId\":" + vendor
                                + ",\"poNumber\":\"FXGL-" + run
                                + "\",\"lines\":[\"x\"]}"))
                .andReturn().getResponse().getStatus());

        assertEquals(baseline + 1, poCountForVendor(vendor),
                "only the receive-fixture PO may exist");
    }

    /** X1: the service layer honours the same contract as the HTTP
     *  edge (direct-call battery, mirrors the PurchasingFkTest shape). */
    @Test
    void serviceLayerHonoursTheEdgeContract() throws Exception {
        long vendor = fixtureVendor();
        long part = fixturePart();
        String pn = partNumbers.get(part);
        Map<String, String> head = new LinkedHashMap<>();
        head.put("vendorId", String.valueOf(vendor));
        head.put("poNumber", "FXS-" + run);

        // Over-width PO number via the service.
        Map<String, String> badHead = new LinkedHashMap<>(head);
        badHead.put("poNumber", "X".repeat(81));
        assertEquals(400, assertValidation(
                () -> purchasing.create(badHead, List.of(Map.of(
                        "partNumber", pn, "quantity", "1")))),
                "service create must throw Validation for the 81-char"
                + " PO number");

        // Happy service create (baseline for the add-line probes).
        long po = purchasing.create(head,
                List.of(Map.of("partNumber", pn, "quantity", "1")));
        poIds.add(po);

        // Over-width description via addLine on an open PO.
        assertEquals(400, assertValidation(
                () -> purchasing.addLine(po, Map.of(
                        "description", "Z".repeat(501),
                        "quantity", "1"))),
                "service addLine must throw Validation for the 501-char"
                + " description");
        // Overflowing quantity via the service.
        assertEquals(400, assertValidation(
                () -> purchasing.addLine(po, Map.of(
                        "partNumber", pn,
                        "quantity", "1000000000000000"))),
                "service addLine must throw Validation for the overflowing"
                + " quantity");
        // Garbage date via updateNotes.
        assertEquals(400, assertValidation(
                () -> purchasing.updateNotes(po, "x", "not-a-date")),
                "service updateNotes must throw Validation for garbage"
                + " dates");
        // Out-of-range date via updateNotes (MySQL DATETIME min 1000).
        assertEquals(400, assertValidation(
                () -> purchasing.updateNotes(po, "x", "0001-01-01")),
                "service updateNotes must throw Validation for the"
                + " year-1 date");
    }

    /** Validation -> 400; any other ErrsException (Invariant/State/...)
     *  or raw exception fails the probe with its semantics attached. */
    private static int assertValidation(
            org.junit.jupiter.api.function.Executable call) {
        try {
            call.execute();
            return 200;
        } catch (ErrsException.Validation e) {
            return 400;
        } catch (ErrsException e) {
            throw new AssertionError(
                    "expected Validation (400) but got "
                    + e.getClass().getSimpleName() + ": "
                    + e.getMessage(), e);
        } catch (Throwable t) {
            throw new AssertionError("expected Validation but got "
                    + t.getClass().getSimpleName() + ": "
                    + t.getMessage(), t);
        }
    }
}
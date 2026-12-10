package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.internal.purchasing.PurchasingService;
import net.errs.internal.vendor.VendorService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

/**
 * Purchasing module: PO lifecycle through the web API and services,
 * engine-owned stock receipt (inventory movements), per-line receipt
 * idempotency, over-receipt/invalid-input rejection, atomic rollback of
 * a failed receive-all, and close.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EnginePurchasingTest {

    @Autowired
    PurchasingService purchasing;
    @Autowired
    VendorService vendors;
    @Autowired
    net.errs.common.engine.EngineHolder engines;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    DataSource ds;

    private long newVendor() {
        String suffix = String.valueOf(System.nanoTime());
        return vendors.create(Map.of(
                "vendorCode", "PVEND-" + suffix,
                "name", "PO TEST VENDOR " + suffix,
                "active", "true"));
    }

    private long newPart() throws Exception {
        try (var c = ds.getConnection()) {
            return TestEnv.insertReturnKey(c,
                    "INSERT INTO parts (part_number, description,"
                    + " stock_item, minimum_quantity, reorder_quantity)"
                    + " VALUES (?, 'PO test stock part', TRUE, 0, 0)",
                    "PPO-" + System.nanoTime());
        }
    }

    private static Map<String, String> line(String partNumber,
                                            String qty, String cost) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("partNumber", partNumber);
        f.put("quantity", qty);
        f.put("unitCost", cost);
        return f;
    }

    private static Map<String, String> freeLine(String desc, String qty,
                                                String cost) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("description", desc);
        f.put("quantity", qty);
        f.put("unitCost", cost);
        return f;
    }

    private BigDecimal onHand(long partId) {
        return engines.engine().readTx(
                c -> engines.engine().inventory().onHand(c, partId));
    }

    private long movementCount(long lineId) {
        return engines.engine().readTx(c -> {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM inventory_movements"
                    + " WHERE purchase_order_line_id = ?",
                    rs -> rs.getLong(1), lineId);
            return n == null ? 0 : n;
        });
    }

    @SuppressWarnings("unchecked")
    private static PurchasingService.PoLine lineOf(long poId,
                                                   PurchasingService svc,
                                                   int index) {
        Map<String, Object> po = svc.get(poId);
        List<PurchasingService.PoLine> lines =
                (List<PurchasingService.PoLine>) po.get("lines");
        return lines.get(index);
    }

    @Test
    void poLifecycleCreatePartialReceiveReceiveAllAndClose()
            throws Exception {
        long vendor = newVendor();
        long part1 = newPart();
        long part2 = newPart();

        long po = purchasing.create(
                Map.of("vendorId", String.valueOf(vendor)),
                List.of(line(numberOf(part1), "2", "10.00"),
                        line(numberOf(part2), "1", "5.50")));
        assertEquals("ordered", purchasing.get(po).get("status"));

        // partial receipt of line 1 through the engine inventory ledger
        PurchasingService.PoLine l1 = lineOf(po, purchasing, 0);
        var partial = purchasing.receive(po, l1.id(), new BigDecimal("1"));
        assertEquals("partial", partial.get("poStatus"));
        assertEquals(0, onHand(part1).compareTo(new BigDecimal("1")));
        assertEquals(1, movementCount(l1.id()));

        // receive-all posts the remainder of every line, atomically
        var all = purchasing.receive(po, null, null);
        assertEquals("received", all.get("poStatus"));
        assertEquals(0, onHand(part1).compareTo(new BigDecimal("2")));
        assertEquals(0, onHand(part2).compareTo(new BigDecimal("1")));
        // line 1: partial (1) + receive-all remainder (1) = 2 movements
        assertEquals(2, movementCount(lineOf(po, purchasing, 0).id()));
        assertEquals(1, movementCount(lineOf(po, purchasing, 1).id()));

        // a fully received PO is terminal: close is rejected
        assertThrows(ErrsException.State.class,
                () -> purchasing.close(po));

        // a second PO can be closed while open (schema terminal:
        // 'cancelled', shown as the closed bucket)
        long po2 = purchasing.create(
                Map.of("vendorId", String.valueOf(vendor)),
                List.of(line(numberOf(part1), "1", "1.00")));
        purchasing.close(po2);
        assertEquals("cancelled", purchasing.get(po2).get("status"));
        assertTrue(purchasing.list("", "closed", 0, 100).stream()
                .anyMatch(r -> r.id() == po2));
        assertTrue(purchasing.list("", "open", 0, 100).stream()
                .noneMatch(r -> r.id() == po2));
    }

    @Test
    void invalidPoInputsRejected() throws Exception {
        long vendor = newVendor();
        // no lines
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.create(
                        Map.of("vendorId", String.valueOf(vendor)),
                        List.of()));
        mvc.perform(post("/api/v1/purchasing")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "vendorId", String.valueOf(vendor),
                        "lines", List.of()))))
                .andExpect(status().isBadRequest());

        long po = purchasing.create(
                Map.of("vendorId", String.valueOf(vendor)),
                List.of(line(numberOf(newPart()), "1", "1.00")));

        // unknown vendor
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.create(
                        Map.of("vendorId", "999999999"),
                        List.of(line(numberOf(newPart()), "1", "1.00"))));
        // zero quantity line
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.addLine(po,
                        Map.of("description", "bad", "quantity", "0",
                                "unitCost", "1")));
        // negative cost line
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.addLine(po,
                        Map.of("description", "bad", "quantity", "1",
                                "unitCost", "-1")));
        // unknown part number
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.addLine(po, Map.of(
                        "partNumber", "NO-SUCH-PART-" + System.nanoTime(),
                        "quantity", "1")));

        PurchasingService.PoLine l1 = lineOf(po, purchasing, 0);
        // zero receive quantity
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.receive(po, l1.id(), BigDecimal.ZERO));
        // over-receipt
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.receive(po, l1.id(),
                        new BigDecimal("99")));
        // free-description line cannot be received into stock
        long poFree = purchasing.create(
                Map.of("vendorId", String.valueOf(vendor)),
                List.of(freeLine("freight charge", "1", "20.00")));
        PurchasingService.PoLine fl = lineOf(poFree, purchasing, 0);
        assertThrows(ErrsException.Validation.class,
                () -> purchasing.receive(poFree, fl.id(),
                        new BigDecimal("1")));
    }

    @Test
    void duplicateReceiptIsIdempotentPerLine() throws Exception {
        long vendor = newVendor();
        long part = newPart();
        long po = purchasing.create(
                Map.of("vendorId", String.valueOf(vendor)),
                List.of(line(numberOf(part), "2", "3.00")));
        PurchasingService.PoLine l1 = lineOf(po, purchasing, 0);

        purchasing.receive(po, l1.id(), new BigDecimal("2"));
        assertEquals(0, onHand(part).compareTo(new BigDecimal("2")));

        // replay of a fully received line: Duplicate, nothing written
        assertThrows(ErrsException.Duplicate.class,
                () -> purchasing.receive(po, l1.id(),
                        new BigDecimal("2")));
        assertEquals(1, movementCount(l1.id()));
        assertEquals(0, onHand(part).compareTo(new BigDecimal("2")));

        // API replay -> 409
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "lineId", l1.id(), "quantity", "2"))))
                .andExpect(status().isConflict());
        assertEquals(1, movementCount(l1.id()));
    }

    @Test
    void receiveRollbackLeavesNoMovement() throws Exception {
        long vendor = newVendor();
        long part = newPart();
        // part line FIRST so a movement is inserted before the failure:
        // the whole receive-all must roll back (no partial stock)
        long po = purchasing.create(
                Map.of("vendorId", String.valueOf(vendor)),
                List.of(line(numberOf(part), "1", "5.00"),
                        freeLine("install labor (no part)", "1", "0.00")));
        assertEquals(0, BigDecimal.ZERO.compareTo(onHand(part)),
                "no stock before receive");

        assertThrows(ErrsException.Validation.class,
                () -> purchasing.receive(po, null, null));

        assertEquals(0, movementCount(lineOf(po, purchasing, 0).id()));
        assertEquals(0, movementCount(lineOf(po, purchasing, 1).id()));
        assertEquals(0, BigDecimal.ZERO.compareTo(onHand(part)),
                "rollback must leave no stock movement");
        assertEquals("ordered", purchasing.get(po).get("status"),
                "PO status must be unchanged after rollback");
    }

    @Test
    void apiEndpointsWork() throws Exception {
        long vendor = newVendor();
        long part = newPart();

        String body = mapper.writeValueAsString(Map.of(
                "vendorId", String.valueOf(vendor),
                "lines", List.of(Map.of(
                        "partNumber", numberOf(part),
                        "quantity", "3",
                        "unitCost", "2.50"))));
        var res = mvc.perform(post("/api/v1/purchasing")
                .contentType("application/json").content(body))
                .andExpect(status().isCreated())
                .andReturn();
        long po = Long.parseLong(res.getResponse().getContentAsString()
                .replaceAll("\\D+", ""));

        mvc.perform(get("/api/v1/purchasing?status=open"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/purchasing/" + po))
                .andExpect(status().isOk());

        // add + delete a line
        var added = mvc.perform(post("/api/v1/purchasing/" + po
                + "/lines")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "description", "extra line",
                        "quantity", "1", "unitCost", "1.00"))))
                .andExpect(status().isCreated())
                .andReturn();
        long lineId = Long.parseLong(added.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        mvc.perform(delete("/api/v1/purchasing/" + po + "/lines/"
                + lineId)).andExpect(status().isOk());

        // receive the part line, then close is rejected (received)
        mvc.perform(post("/api/v1/purchasing/" + po + "/receive")
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of(
                        "lineId", lineOf(po, purchasing, 0).id(),
                        "quantity", "3"))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/purchasing/" + po + "/close"))
                .andExpect(status().isConflict());
    }

    private String numberOf(long partId) {
        try (var c = ds.getConnection();
             var ps = c.prepareStatement(
                     "SELECT part_number FROM parts WHERE part_id = ?")) {
            ps.setLong(1, partId);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
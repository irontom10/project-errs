package net.errs.internal.purchasing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.engine.ErrsException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** FIXES-FK HANDOFF fix: a raw partId on a PO line carried straight
 *  into fk_po_line_part (Invariant 500). The line edge now validates
 *  the part reference before insert (Validation 400), for both the
 *  create and the add-line paths; the part-number resolution path and
 *  the free-description path keep their 200 baselines. */
@SpringBootTest
@ActiveProfiles("dev")
class PurchasingFkTest {

    private static final long MISSING = 999999999L;

    @Autowired
    PurchasingService purchasing;
    @Autowired
    DataSource ds;

    private long fixturePart(String number) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO parts (part_number, description)"
                     + " VALUES (?, ?)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, number);
            ps.setString(2, "FK fixture part");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long fixtureVendor() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO vendors (name, active)"
                     + " VALUES (?, TRUE)",
                     java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "FK fixture vendor");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void dropPart(long id) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM purchase_order_lines WHERE part_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM parts WHERE part_id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    private long poCount() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM purchase_orders WHERE notes = ?")) {
            ps.setString(1, "FK-TAG");
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void bogusPartIdOnCreateAndAddLineIsRejectedAtTheEdge() throws Exception {
        String run = String.valueOf(System.nanoTime());
        long part = fixturePart("FKP-" + run);
        long vendor = fixtureVendor();
        try {
            Map<String, String> head = new LinkedHashMap<>();
            head.put("vendorId", String.valueOf(vendor));
            head.put("poNumber", "FKPO-" + run);
            head.put("notes", "FK-TAG");
            Map<String, String> line = new LinkedHashMap<>();
            line.put("partId", String.valueOf(MISSING));
            line.put("description", "dangling ref with description");
            line.put("quantity", "1");
            assertThrows(ErrsException.Validation.class,
                    () -> purchasing.create(head, List.of(line)));
            Map<String, String> head2 = new LinkedHashMap<>(head);
            head2.put("poNumber", "FKPO2-" + run);
            assertThrows(ErrsException.Validation.class,
                    () -> purchasing.addLine(
                            purchasing.create(head2, List.of(Map.of(
                                    "partNumber", "FKP-" + run,
                                    "quantity", "1"))),
                            Map.of("partId", String.valueOf(MISSING),
                                    "description", "x", "quantity", "1")));

            // Happy path: the fixture part inserts (a reject-everything
            // fix would fail this).
            long po = purchasing.create(head, List.of(Map.of(
                    "partNumber", "FKP-" + run, "quantity", "2")));
            assertTrue(po > 0);
            Map<String, Object> got = purchasing.get(po);
            @SuppressWarnings("unchecked")
            List<?> lines = (List<?>) got.get("lines");
            assertEquals(1, lines.size());

            // Rollback: the rejected creates left no PO rows behind.
            assertEquals(2, poCount(),
                    "only the two happy-path POs may exist");
        } finally {
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM purchase_order_lines WHERE"
                         + " purchase_order_id IN (SELECT purchase_order_id"
                         + " FROM purchase_orders WHERE notes = ?)")) {
                ps.setString(1, "FK-TAG");
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM purchase_orders WHERE notes = ?")) {
                ps.setString(1, "FK-TAG");
                ps.executeUpdate();
            }
            try (Connection c = ds.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM vendors WHERE name = ?")) {
                ps.setString(1, "FK fixture vendor");
                ps.executeUpdate();
            }
            dropPart(part);
        }
    }
}

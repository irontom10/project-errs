package net.errs.engine.inventory;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;

/**
 * Inventory ledger (errs_db_2_0 design: append-only movements, stock on
 * hand DERIVED by summation — no mutable OnHand column, fixing the legacy
 * unguarded-decrement defect class, kb/08 §3).
 *
 * <p>Movement timing matches verified legacy behavior: stock items
 * decrement when a part line is added to an open WO (not at close-out),
 * receipts increment when a PO line is received. Corrections are
 * compensating 'reversal'/'adjustment' rows, never edits.
 *
 * <p>Negative-stock policy is explicit configuration:
 * {@code REJECT} (default — legacy allowed it unguarded: 19 historical
 * parts negative), {@code ALLOW} (parity mode), never silent.
 */
public final class InventoryService {

    public enum NegativePolicy { REJECT, ALLOW }

    /** Result of a movement attempt under REJECT policy. */
    public record MovementResult(long movementId, BigDecimal newOnHand,
                                 boolean wouldHaveBeenNegative) {}

    private final EngineDb db;
    private final long locationId;
    private final NegativePolicy negativePolicy;

    public InventoryService(EngineDb db, long locationId,
                            NegativePolicy negativePolicy) {
        this.db = db;
        this.locationId = locationId;
        this.negativePolicy = negativePolicy;
    }

    public EngineDb db() { return db; }
    public long locationId() { return locationId; }

    /** Derived stock on hand: SUM(quantity_change) for part+location. */
    public BigDecimal onHand(Connection conn, long partId) {
        try {
            BigDecimal v = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(quantity_change), 0) FROM inventory_movements"
                    + " WHERE part_id = ? AND stock_location_id = ?",
                    rs -> rs.getBigDecimal(1), partId, locationId);
            return v == null ? BigDecimal.ZERO : v;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("on-hand query failed", e);
        }
    }

    /**
     * Append one movement inside the caller's transaction.
     *
     * @param kind one of receipt/sale/return/transfer/adjustment/count/reversal
     * @param quantityChange signed; must be nonzero (DB constraint)
     */
    public MovementResult record(Connection conn, long partId, String kind,
                                 BigDecimal quantityChange, Long workOrderPartId,
                                 Long purchaseOrderLineId, BigDecimal unitCost,
                                 String reference, String notes) {
        if (quantityChange == null || quantityChange.signum() == 0) {
            throw new ErrsException.Validation("movement quantity must be nonzero");
        }
        BigDecimal current = onHand(conn, partId);
        BigDecimal projected = current.add(quantityChange);
        boolean negative = projected.signum() < 0;
        if (negative && negativePolicy == NegativePolicy.REJECT) {
            throw new ErrsException.Validation(
                    "part " + partId + " would go negative (on hand " + current
                    + " " + quantityChange + " = " + projected
                    + "); policy REJECT — use an adjustment or ALLOW policy");
        }
        long id;
        try {
            id = EngineDb.insertReturnKey(conn,
                    "INSERT INTO inventory_movements (part_id, stock_location_id,"
                    + " quantity_change, movement_kind, purchase_order_line_id,"
                    + " work_order_part_id, unit_cost, reference, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    partId, locationId, quantityChange, kind,
                    purchaseOrderLineId, workOrderPartId, unitCost, reference,
                    notes);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("inventory movement insert failed", e);
        }
        return new MovementResult(id, projected, negative);
    }

    /** Convenience: WO part consumption (legacy Stock=1 decrement timing). */
    public MovementResult consumeForWoPart(Connection conn, long partId,
                                           BigDecimal quantity,
                                           long workOrderPartId,
                                           BigDecimal unitCost) {
        return record(conn, partId, "sale", quantity.negate(), workOrderPartId,
                null, unitCost, "WO#" + workOrderPartId, null);
    }

    /** Convenience: compensating restore (open-WO delete / return). */
    public MovementResult reverseConsumption(Connection conn, long partId,
                                             BigDecimal quantity,
                                             long workOrderPartId,
                                             String reason) {
        return record(conn, partId, "reversal", quantity, workOrderPartId,
                null, null, "REVERSE-WO#" + workOrderPartId, reason);
    }

    /** Convenience: PO receipt (legacy "Qty Rec" increments OnHand). */
    public MovementResult receivePoLine(Connection conn, long partId,
                                        BigDecimal quantity,
                                        long purchaseOrderLineId,
                                        BigDecimal unitCost) {
        return record(conn, partId, "receipt", quantity, null,
                purchaseOrderLineId, unitCost, "PO#" + purchaseOrderLineId, null);
    }

    /** Manual stock adjustment (count correction etc.). */
    public MovementResult adjust(Connection conn, long partId,
                                 BigDecimal delta, String reason) {
        return record(conn, partId, "adjustment", delta, null, null, null,
                "ADJUST", reason);
    }
}

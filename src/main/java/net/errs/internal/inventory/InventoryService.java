package net.errs.internal.inventory;

import java.math.BigDecimal;
import java.util.List;
import javax.sql.DataSource;
import net.errs.engine.EngineHolder;
import net.errs.common.web.ShopContext;
import net.errs.common.web.ListGrid;
import java.util.Map;
import java.util.ArrayList;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import net.errs.engine.inventory.InventoryService.NegativePolicy;
import org.springframework.stereotype.Service;

/**
 * Inventory module reads and the one stock mutation path.
 *
 * <p>On hand is DERIVED by summation of inventory_movements per
 * part/location (errs_db_2_0 design; kb/08 §3). Valuation is a
 * read-only display figure: on hand x latest known cost (latest
 * movement cost, falling back to vendor_parts.last_unit_cost),
 * computed with {@link Money} — never posted anywhere.
 *
 * <p>The stock adjustment form writes through the engine
 * {@link net.errs.engine.inventory.InventoryService} (NegativePolicy
 * REJECT by configuration), never through ad-hoc SQL.
 */
@Service
public class InventoryService {

    /** One page of a list query. */
    public record Page<T>(List<T> items, long total, int page, int size) {
        public int pages() {
            return size <= 0 ? 0 : (int) ((total + size - 1) / size);
        }
    }

    public record OnHandRow(long partId, String partNumber,
                            String description, boolean stockItem,
                            long stockLocationId, String locationCode,
                            BigDecimal onHand, BigDecimal minimumQuantity,
                            BigDecimal reorderQuantity,
                            boolean low) {}

    public record ValueRow(long partId, String partNumber,
                           String description, long stockLocationId,
                           String locationCode, BigDecimal onHand,
                           BigDecimal latestCost, BigDecimal value) {}

    public record MovementRow(long movementId, long partId,
                              String occurredAt, String partNumber,
                              String description,
                              String locationCode, BigDecimal quantityChange,
                              String movementKind, BigDecimal unitCost,
                              String reference, String woNumber,
                              String vendorName) {}

    public record LocationRow(long stockLocationId, String code,
                              String description) {}

    private final EngineDb db;
    private final EngineHolder engines;
    private final long shopId;

    public InventoryService(DataSource dataSource, EngineHolder engines,
                            ShopContext shop) {
        this.db = new EngineDb(dataSource);
        this.engines = engines;
        this.shopId = shop.shopId();
    }

    public List<LocationRow> locations() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT stock_location_id, code, description"
                + " FROM stock_locations WHERE shop_id = ?"
                + " ORDER BY stock_location_id",
                rs -> new LocationRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)), shopId));
    }

    /** On hand by stock location for the served shop. */
    private static final String STOCK_BALANCE = "(SELECT COALESCE(SUM(m.quantity_change),0)"
            + " FROM inventory_movements m WHERE m.part_id=p.part_id"
            + " AND m.stock_location_id=sl.stock_location_id)";

    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("partNumber","Part Number","text","p.part_number"),
                new ListGrid.Column("description","Description","text","p.description"),
                new ListGrid.Column("location","Location","text","sl.code"),
                new ListGrid.Column("onHand","On Hand","number",STOCK_BALANCE),
                new ListGrid.Column("minimum","Min Quantity","number","p.minimum_quantity"),
                new ListGrid.Column("reorder","Reorder Quantity","number","p.reorder_quantity"),
                new ListGrid.Column("low","Low","text","CASE WHEN " + STOCK_BALANCE
                        + " < p.minimum_quantity THEN 'LOW' ELSE '' END"));
    }

    public Page<OnHandRow> onHand(String q, Long locationId, int page, int size) {
        return onHand(q, locationId, page, size, Map.of());
    }

    public Page<OnHandRow> onHand(String q, Long locationId, int page, int size,
                                  Map<String,String> form) {
        String query = q == null ? "" : q.trim();
        int limit = Math.min(500, Math.max(1,size));
        var columns = listColumns();
        var sort = ListGrid.sort(form, columns, "partNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "p.part_id, sl.code, sl.stock_location_id");
        String from = " FROM parts p JOIN stock_locations sl ON sl.shop_id = ?"
                + (locationId == null ? "" : " AND sl.stock_location_id = ?")
                + " WHERE p.stock_item = TRUE AND (" + queryFilter() + ")" + filters.sql();
        var args = new ArrayList<Object>();
        args.add(shopId);
        if (locationId != null) args.add(locationId);
        java.util.Collections.addAll(args,query,query,query,query);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,"SELECT COUNT(*)" + from,
                    rs -> rs.getLong(1),args.toArray());
            long count = n == null ? 0 : n;
            int actual = (int)Math.max(1L,Math.min((long)page,Math.max(1L,(count+limit-1)/limit)));
            var params = new ArrayList<>(args);
            params.add(limit);
            params.add((long)(actual-1)*limit);
            // Page the keys before computing display-only balances. Sort/filter
            // on balance necessarily evaluates the ledger over matching keys.
            String outerOrder = order.replace("p.part_id","pg.part_id")
                    .replace("p.part_number","pg.part_number").replace("p.description","pg.description")
                    .replace("p.minimum_quantity","pg.minimum_quantity")
                    .replace("p.reorder_quantity","pg.reorder_quantity")
                    .replace("sl.stock_location_id","pg.stock_location_id").replace("sl.code","pg.code");
            String balance = STOCK_BALANCE.replace("p.part_id","pg.part_id")
                    .replace("sl.stock_location_id","pg.stock_location_id");
            List<OnHandRow> rows = EngineDb.queryList(conn,
                    "SELECT pg.part_id,pg.part_number,pg.description,pg.stock_item,"
                    + " pg.stock_location_id,pg.code," + balance
                    + ",pg.minimum_quantity,pg.reorder_quantity"
                    + " FROM (SELECT p.part_id,p.part_number,p.description,p.stock_item,"
                    + " sl.stock_location_id,sl.code,p.minimum_quantity,p.reorder_quantity"
                    + from + " ORDER BY " + order + " LIMIT ? OFFSET ?) pg ORDER BY " + outerOrder,
                    rs -> {
                        BigDecimal onHand=rs.getBigDecimal(7), min=rs.getBigDecimal(8);
                        return new OnHandRow(rs.getLong(1),rs.getString(2),rs.getString(3),
                                rs.getBoolean(4),rs.getLong(5),rs.getString(6),onHand,min,
                                rs.getBigDecimal(9),min != null && onHand.compareTo(min)<0);
                    },params.toArray());
            return new Page<>(rows,count,actual,limit);
        });
    }

    /** Grid columns for the standing low-stock list: the inventory list
     *  shapes minus the derived LOW flag (the standing predicate already
     *  implies it). */
    public static List<ListGrid.Column> lowColumns() {
        return List.of(
                new ListGrid.Column("partNumber","Part Number","text","p.part_number"),
                new ListGrid.Column("description","Description","text","p.description"),
                new ListGrid.Column("location","Location","text","sl.code"),
                new ListGrid.Column("onHand","On Hand","number",STOCK_BALANCE),
                new ListGrid.Column("minimum","Min Quantity","number","p.minimum_quantity"),
                new ListGrid.Column("reorder","Reorder Quantity","number","p.reorder_quantity"));
    }

    /** Paged low-stock list: COUNT and rows share ONE predicate (stock
     *  parts with a minimum, on hand below it), sorting applies before
     *  LIMIT, part/location is the unique tie breaker. */
    public ListGrid.Page<OnHandRow> lowPage(int page, int size,
                                            Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = lowColumns();
        var sort = ListGrid.sort(form, columns, "partNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "p.part_id, sl.stock_location_id");
        String predicate = " FROM parts p JOIN stock_locations sl"
                + " ON sl.shop_id = ?"
                + " WHERE p.stock_item = TRUE AND p.minimum_quantity"
                + " IS NOT NULL AND " + STOCK_BALANCE
                + " < p.minimum_quantity" + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<OnHandRow> rows = EngineDb.queryList(conn,
                    "SELECT p.part_id, p.part_number, p.description,"
                    + " p.stock_item, sl.stock_location_id, sl.code,"
                    + STOCK_BALANCE + ", p.minimum_quantity,"
                    + " p.reorder_quantity" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> {
                        BigDecimal onHand = rs.getBigDecimal(7);
                        BigDecimal min = rs.getBigDecimal(8);
                        return new OnHandRow(rs.getLong(1), rs.getString(2),
                                rs.getString(3), rs.getBoolean(4),
                                rs.getLong(5), rs.getString(6), onHand, min,
                                rs.getBigDecimal(9),
                                min != null && onHand.compareTo(min) < 0);
                    }, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    private static String queryFilter() {
        return " ? = '' OR p.part_number = ?"
                + " OR p.part_number LIKE CONCAT(?, '%')"
                + " OR p.description LIKE CONCAT('%', ?, '%')";
    }

    /** Standing low-stock list: on hand below minimum_quantity. */
    public List<OnHandRow> lowStock() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT * FROM (SELECT p.part_id, p.part_number, p.description,"
                + " p.stock_item, sl.stock_location_id, sl.code,"
                + " (SELECT COALESCE(SUM(m.quantity_change), 0)"
                + "  FROM inventory_movements m WHERE m.part_id ="
                + "  p.part_id AND m.stock_location_id ="
                + "  sl.stock_location_id) AS on_hand,"
                + " p.minimum_quantity, p.reorder_quantity"
                + " FROM parts p JOIN stock_locations sl ON sl.shop_id = ?"
                + " WHERE p.stock_item = TRUE AND p.minimum_quantity"
                + " IS NOT NULL) stock WHERE stock.on_hand < stock.minimum_quantity"
                + " ORDER BY stock.part_number, stock.code",
                rs -> {
                    BigDecimal onHand = rs.getBigDecimal(7);
                    BigDecimal min = rs.getBigDecimal(8);
                    return new OnHandRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getBoolean(4),
                            rs.getLong(5), rs.getString(6), onHand, min,
                            rs.getBigDecimal(9),
                            onHand.compareTo(min) < 0);
                }, shopId));
    }

    /**
     * One row of the legacy "Receive Ordered Inventory" list
     * (frmInventoryListOnOrder, kb/07 live-verified): parts with
     * Stock=1 AND ReorderQuan>=1; the On Order column carries the
     * reorder quantity. Legacy Received-column bookkeeping marker
     * (Receive All = Received:=ReorderQuan, never moves OnHand) has
     * no ERRS column — receipts post real movements via purchasing.
     */
    public record OnOrderRow(long partId, String partNumber,
                             String description, String locationCode,
                             BigDecimal received, BigDecimal onOrder,
                             BigDecimal onHand, BigDecimal latestCost,
                             BigDecimal retailA) {}

    public java.util.List<OnOrderRow> onOrder() {
        return db.inTx(conn -> {
            Long levelA = EngineDb.querySingle(conn,
                    "SELECT price_level_id FROM price_levels"
                    + " WHERE shop_id = ? AND code = 'A'",
                    rs -> rs.getLong(1), shopId);
            return EngineDb.queryList(conn,
                    "SELECT p.part_id, p.part_number, p.description,"
                    + " sl.code,"
                    + " p.reorder_quantity AS on_order,"
                    + " (SELECT COALESCE(SUM(m.quantity_change), 0)"
                    + "  FROM inventory_movements m"
                    + "  JOIN purchase_order_lines pol"
                    + "  ON pol.purchase_order_line_id ="
                    + "  m.purchase_order_line_id"
                    + "  JOIN purchase_orders po"
                    + "  ON po.purchase_order_id ="
                    + "  pol.purchase_order_id"
                    + "  WHERE m.part_id = p.part_id AND po.shop_id = ?"
                    + "  AND po.status"
                    + "  IN ('draft','ordered','partial')) AS received,"
                    + " (SELECT COALESCE(SUM(m.quantity_change), 0)"
                    + "  FROM inventory_movements m WHERE m.part_id ="
                    + "  p.part_id AND m.stock_location_id ="
                    + "  sl.stock_location_id) AS on_hand,"
                    + " COALESCE((SELECT m2.unit_cost FROM inventory_movements"
                    + "  m2 WHERE m2.part_id = p.part_id AND"
                    + "  m2.stock_location_id = sl.stock_location_id"
                    + "  AND m2.unit_cost IS NOT NULL"
                    + "  ORDER BY m2.occurred_at DESC, m2.movement_id DESC"
                    + "  LIMIT 1),"
                    + "  (SELECT vp.last_unit_cost FROM vendor_parts vp"
                    + "   WHERE vp.part_id = p.part_id AND"
                    + "   vp.last_unit_cost IS NOT NULL"
                    + "   ORDER BY vp.updated_at DESC LIMIT 1))"
                    + " AS latest_cost,"
                    + " (SELECT pp.unit_price FROM part_prices pp"
                    + "  WHERE pp.part_id = p.part_id AND"
                    + "  pp.price_level_id = ?) AS retail_a"
                    + " FROM parts p JOIN stock_locations sl"
                    + " ON sl.shop_id = ?"
                    + " WHERE p.stock_item = TRUE AND p.reorder_quantity"
                    + " >= 1"
                    + " ORDER BY p.part_number, sl.code",
                    rs -> new OnOrderRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getBigDecimal(6), rs.getBigDecimal(5),
                            rs.getBigDecimal(7), rs.getBigDecimal(8),
                            rs.getBigDecimal(9)),
                    shopId, levelA, shopId);
        });
    }

    /** Grid columns for the On-Order list (legacy frmInventoryListOnOrder).
     *  The part and location ids stay row keys / tie breakers, never
     *  columns. */
    public static List<ListGrid.Column> onOrderColumns() {
        return List.of(
                new ListGrid.Column("partNumber", "Part Number", "text",
                        "b.part_number"),
                new ListGrid.Column("description", "Part Description",
                        "text", "b.description"),
                new ListGrid.Column("location", "Bin", "text",
                        "b.location_code"),
                new ListGrid.Column("received", "Received", "number",
                        "b.received"),
                new ListGrid.Column("onOrder", "On Order", "number",
                        "b.reorder_quantity"),
                new ListGrid.Column("onHand", "On Hand", "number",
                        "b.on_hand"),
                new ListGrid.Column("latestCost", "Cost", "number",
                        "b.latest_cost"),
                new ListGrid.Column("retailA", "Retail", "number",
                        "b.retail_a"));
    }

    /** Paged on-order list: COUNT and rows share ONE derived-table
     *  predicate, sorting applies before LIMIT, (part_id, location_id)
     *  is the unique tie breaker. The standing predicate (stock items
     *  at or over the reorder point) stays; null costs stay null. */
    public ListGrid.Page<OnOrderRow> onOrderPage(int page, int size,
                                                 Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = onOrderColumns();
        var sort = ListGrid.sort(form, columns, "partNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "b.part_id, b.location_id");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String base = "SELECT p.part_id, p.part_number, p.description,"
                + " sl.code AS location_code,"
                + " sl.stock_location_id AS location_id,"
                + " p.reorder_quantity,"
                + " (SELECT COALESCE(SUM(m.quantity_change), 0)"
                + "  FROM inventory_movements m"
                + "  JOIN purchase_order_lines pol"
                + "  ON pol.purchase_order_line_id ="
                + "  m.purchase_order_line_id"
                + "  JOIN purchase_orders po"
                + "  ON po.purchase_order_id ="
                + "  pol.purchase_order_id"
                + "  WHERE m.part_id = p.part_id AND po.shop_id = ?"
                + "  AND po.status"
                + "  IN ('draft','ordered','partial')) AS received,"
                + " (SELECT COALESCE(SUM(m.quantity_change), 0)"
                + "  FROM inventory_movements m WHERE m.part_id ="
                + "  p.part_id AND m.stock_location_id ="
                + "  sl.stock_location_id) AS on_hand,"
                + " COALESCE((SELECT m2.unit_cost FROM inventory_movements"
                + "  m2 WHERE m2.part_id = p.part_id AND"
                + "  m2.stock_location_id = sl.stock_location_id"
                + "  AND m2.unit_cost IS NOT NULL"
                + "  ORDER BY m2.occurred_at DESC, m2.movement_id DESC"
                + "  LIMIT 1),"
                + "  (SELECT vp.last_unit_cost FROM vendor_parts vp"
                + "   WHERE vp.part_id = p.part_id AND"
                + "   vp.last_unit_cost IS NOT NULL"
                + "   ORDER BY vp.updated_at DESC LIMIT 1))"
                + " AS latest_cost,"
                + " (SELECT pp.unit_price FROM part_prices pp"
                + "  WHERE pp.part_id = p.part_id AND"
                + "  pp.price_level_id = ?) AS retail_a"
                + " FROM parts p JOIN stock_locations sl"
                + " ON sl.shop_id = ?"
                + " WHERE p.stock_item = TRUE AND p.reorder_quantity"
                + " >= 1";
        String predicate = " FROM (" + base + ") b WHERE 1 = 1"
                + " AND (? = '' OR b.part_number LIKE CONCAT(?, '%')"
                + " OR b.description LIKE CONCAT('%', ?, '%'))"
                + filters.sql();
        return db.inTx(conn -> {
            Long levelA = EngineDb.querySingle(conn,
                    "SELECT price_level_id FROM price_levels"
                    + " WHERE shop_id = ? AND code = 'A'",
                    rs -> rs.getLong(1), shopId);
            List<Object> args = new ArrayList<>();
            args.add(shopId);
            args.add(levelA);
            args.add(shopId);
            java.util.Collections.addAll(args, query, query, query);
            args.addAll(filters.args());
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<OnOrderRow> rows = EngineDb.queryList(conn,
                    "SELECT b.part_id, b.part_number, b.description,"
                    + " b.location_code, b.received, b.reorder_quantity,"
                    + " b.on_hand, b.latest_cost, b.retail_a"
                    + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    rs -> new OnOrderRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getBigDecimal(5), rs.getBigDecimal(6),
                            rs.getBigDecimal(7), rs.getBigDecimal(8),
                            rs.getBigDecimal(9)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /**
     * Read-only valuation: on hand x latest cost per part/location.
     * Latest cost = most recent movement with a cost, else the vendor
     * part's last_unit_cost. Display only; never posted.
     */
    public record ValueSummary(List<ValueRow> rows, BigDecimal total) {}

    private static final String VALUATION_ROWS =
            "SELECT p.part_id, p.part_number, p.description,"
                    + " sl.stock_location_id, sl.code,"
                    + " (SELECT COALESCE(SUM(m.quantity_change), 0)"
                    + "  FROM inventory_movements m WHERE m.part_id ="
                    + "  p.part_id AND m.stock_location_id ="
                    + "  sl.stock_location_id) AS on_hand,"
                    + " COALESCE((SELECT m2.unit_cost FROM inventory_movements"
                    + "  m2 WHERE m2.part_id = p.part_id AND"
                    + "  m2.stock_location_id = sl.stock_location_id"
                    + "  AND m2.unit_cost IS NOT NULL"
                    + "  ORDER BY m2.occurred_at DESC, m2.movement_id DESC"
                    + "  LIMIT 1),"
                    + "  (SELECT vp.last_unit_cost FROM vendor_parts vp"
                    + "   WHERE vp.part_id = p.part_id AND"
                    + "   vp.last_unit_cost IS NOT NULL"
                    + "   ORDER BY vp.updated_at DESC LIMIT 1))"
                    + " AS latest_cost"
                    + " FROM parts p JOIN stock_locations sl"
                    + " ON sl.shop_id = ? WHERE p.stock_item = TRUE";

    /** On-demand display-only scalar. Exact DECIMAL ROUND matches
     * Money.product's per-line HALF_UP rounding before summation. */
    public BigDecimal valuationTotal() {
        return db.inTx(conn -> {
            BigDecimal value = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(ROUND(v.on_hand"
                    + " * COALESCE(v.latest_cost, 0), 2)), 0)"
                    + " FROM (" + VALUATION_ROWS + ") v",
                    rs -> rs.getBigDecimal(1), shopId);
            return Money.round2(Money.nz(value));
        });
    }

    public ValueSummary valuation() {
        return db.inTx(conn -> {
            List<ValueRow> rows = EngineDb.queryList(conn,
                    VALUATION_ROWS + " ORDER BY part_number, code",
                    rs -> new ValueRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getLong(4), rs.getString(5),
                            rs.getBigDecimal(6), rs.getBigDecimal(7),
                            null), shopId);
            BigDecimal total = BigDecimal.ZERO;
            List<ValueRow> valued = new java.util.ArrayList<>();
            for (ValueRow r : rows) {
                BigDecimal cost = r.latestCost() == null
                        ? BigDecimal.ZERO : r.latestCost();
                BigDecimal value = Money.product(Money.nz(r.onHand()), cost);
                total = Money.sum(total, value);
                valued.add(new ValueRow(r.partId(), r.partNumber(),
                        r.description(), r.stockLocationId(),
                        r.locationCode(), r.onHand(), r.latestCost(),
                        value));
            }
            return new ValueSummary(valued, Money.round2(total));
        });
    }

    /** Inventory transaction history (movements with WO/vendor refs). */
    public Page<MovementRow> movements(String q, int page, int size) {
        String query = q == null ? "" : q.trim();
        int p = Math.max(1, page);
        int s = Math.min(500, Math.max(1, size));
        return db.inTx(conn -> {
            Long total = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM inventory_movements m"
                    + " JOIN parts p ON p.part_id = m.part_id"
                    + " JOIN stock_locations sl"
                    + " ON sl.stock_location_id = m.stock_location_id"
                    + " WHERE sl.shop_id = ? AND ("
                    + " ? = '' OR p.part_number LIKE CONCAT(?, '%')"
                    + " OR m.reference LIKE CONCAT('%', ?, '%')"
                    + " OR p.description LIKE CONCAT('%', ?, '%'))",
                    rs -> rs.getLong(1), shopId, query, query, query, query);
            List<MovementRow> rows = EngineDb.queryList(conn,
                    "SELECT m.movement_id, p.part_id, m.occurred_at,"
                    + " p.part_number, p.description, sl.code,"
                    + " m.quantity_change,"
                    + " m.movement_kind, m.unit_cost, m.reference,"
                    + " wo.work_order_number, v.name"
                    + " FROM inventory_movements m"
                    + " JOIN parts p ON p.part_id = m.part_id"
                    + " JOIN stock_locations sl"
                    + " ON sl.stock_location_id = m.stock_location_id"
                    + " LEFT JOIN work_order_parts wop"
                    + " ON wop.work_order_part_id = m.work_order_part_id"
                    + " LEFT JOIN work_orders wo"
                    + " ON wo.work_order_id = wop.work_order_id"
                    + " LEFT JOIN purchase_order_lines pol"
                    + " ON pol.purchase_order_line_id ="
                    + " m.purchase_order_line_id"
                    + " LEFT JOIN purchase_orders po"
                    + " ON po.purchase_order_id = pol.purchase_order_id"
                    + " LEFT JOIN vendors v ON v.vendor_id = po.vendor_id"
                    + " WHERE sl.shop_id = ? AND ("
                    + " ? = '' OR p.part_number LIKE CONCAT(?, '%')"
                    + " OR m.reference LIKE CONCAT('%', ?, '%')"
                    + " OR p.description LIKE CONCAT('%', ?, '%'))"
                    + " ORDER BY m.movement_id DESC LIMIT ? OFFSET ?",
                    rs -> new MovementRow(rs.getLong(1), rs.getLong(2),
                            String.valueOf(rs.getTimestamp(3)),
                            rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getBigDecimal(7),
                            rs.getString(8), rs.getBigDecimal(9),
                            rs.getString(10), rs.getString(11),
                            rs.getString(12)),
                    shopId, query, query, query, query, s, (p - 1) * s);
            return new Page<>(rows, total == null ? 0 : total, p, s);
        });
    }

    /** Grid columns for the Inventory History ledger. The movement id
     *  stays the tie breaker and a row key, never a column. */
    public static List<ListGrid.Column> historyColumns() {
        return List.of(
                new ListGrid.Column("occurredAt","Date","date","m.occurred_at"),
                new ListGrid.Column("partNumber","Part #","text","p.part_number"),
                new ListGrid.Column("description","Description","text","p.description"),
                new ListGrid.Column("location","Location","text","sl.code"),
                new ListGrid.Column("quantityChange","Qty Change","number","m.quantity_change"),
                new ListGrid.Column("movementKind","Kind","text","m.movement_kind"),
                new ListGrid.Column("unitCost","Unit Cost","number","m.unit_cost"),
                new ListGrid.Column("reference","Reference","text","COALESCE(m.reference,'')"),
                new ListGrid.Column("woNumber","WO #","text","COALESCE(wo.work_order_number,'')"),
                new ListGrid.Column("vendorName","Vendor","text","COALESCE(v.name,'')"));
    }

    /** Paged movement ledger: COUNT and rows share ONE predicate,
     *  sorting applies before LIMIT, movement_id is the unique tie
     *  breaker. Null unit costs stay null (the domain defines no zero
     *  for costless movements). */
    public ListGrid.Page<MovementRow> historyPage(int page, int size,
                                                  Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = historyColumns();
        var sort = ListGrid.sort(form, columns, "occurredAt");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "m.movement_id");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String predicate = " FROM inventory_movements m"
                + " JOIN parts p ON p.part_id = m.part_id"
                + " JOIN stock_locations sl"
                + " ON sl.stock_location_id = m.stock_location_id"
                + " LEFT JOIN work_order_parts wop"
                + " ON wop.work_order_part_id = m.work_order_part_id"
                + " LEFT JOIN work_orders wo"
                + " ON wo.work_order_id = wop.work_order_id"
                + " LEFT JOIN purchase_order_lines pol"
                + " ON pol.purchase_order_line_id ="
                + " m.purchase_order_line_id"
                + " LEFT JOIN purchase_orders po"
                + " ON po.purchase_order_id = pol.purchase_order_id"
                + " LEFT JOIN vendors v ON v.vendor_id = po.vendor_id"
                + " WHERE sl.shop_id = ? AND ("
                + " ? = '' OR p.part_number LIKE CONCAT(?, '%')"
                + " OR m.reference LIKE CONCAT('%', ?, '%')"
                + " OR p.description LIKE CONCAT('%', ?, '%'))"
                + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        java.util.Collections.addAll(args, query, query, query, query);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<MovementRow> rows = EngineDb.queryList(conn,
                    "SELECT m.movement_id, p.part_id, m.occurred_at,"
                    + " p.part_number, p.description, sl.code,"
                    + " m.quantity_change,"
                    + " m.movement_kind, m.unit_cost, m.reference,"
                    + " wo.work_order_number, v.name" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new MovementRow(rs.getLong(1), rs.getLong(2),
                            String.valueOf(rs.getTimestamp(3)),
                            rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getBigDecimal(7),
                            rs.getString(8), rs.getBigDecimal(9),
                            rs.getString(10), rs.getString(11),
                            rs.getString(12)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** notes TEXT width (errs_db_2 / portable-v1.sql parity). */
    private static final int NOTES_MAX = 65535;

    /**
     * Stock count correction: one compensating 'adjustment' movement
     * through the engine InventoryService (NegativePolicy respected,
     * atomic via EngineDb.inTx). Never writes parts or balances directly.
     */
    public BigDecimal adjust(long partId, BigDecimal delta, String reason) {
        if (delta == null || delta.signum() == 0) {
            throw new ErrsException.Validation(
                    "adjustment quantity must be nonzero");
        }
        // QA F4 width contract: inventory_movements.quantity_change
        // DECIMAL(18,4); overflow is a Validation, not a database
        // Invariant.
        final BigDecimal qty =
                Money.fitWidth(delta, 18, 4, "adjustment quantity");
        // QA F4 width contract: the reason lands in movement notes
        // TEXT (65535 bytes, counted in UTF-8 — utf8mb4); over-width
        // is a Validation, not a database Invariant.
        final String note = reason == null || reason.isBlank()
                ? "manual count correction"
                : reason.trim();
        if (note.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > NOTES_MAX) {
            throw new ErrsException.Validation(
                    "reason too long (max " + NOTES_MAX + " bytes)");
        }
        return engines.engine().db().inTx(conn -> {
            Long stock = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM parts WHERE part_id = ?"
                    + " AND stock_item = TRUE", rs -> rs.getLong(1), partId);
            if (stock == null || stock == 0) {
                throw new ErrsException.Validation(
                        "unknown or non-stock part id " + partId);
            }
            net.errs.engine.inventory.InventoryService inv =
                    engines.engine().inventory();
            net.errs.engine.inventory.InventoryService.MovementResult res =
                    inv.adjust(conn, partId, qty, note);
            return res.newOnHand();
        });
    }

    /** Negative policy in force (for page display). */
    public NegativePolicy negativePolicy() {
        return engines.engine().config().negativePolicy();
    }

    // ---- Backorder / Worth (legacy frmInventoryPartsBackorder,
    // frmInventoryWorth; corpus "Parts Currently On Order" /
    // "Current Inventory Worth") ------------------------------------

    /**
     * One row of the legacy "Parts Currently On Order" backorder
     * report: a part-level (legacy tblParts is per-part; no location
     * column) view of stock parts at the reorder point. On Hand sums
     * the movement ledger over the served shop's locations; Unit Cost
     * is the average/latest-cost derivation used by valuation
     * (latest shop movement cost, falling back to vendor_parts);
     * Total Cost = ReorderQuan x Unit Cost (legacy GroupFooter sums
     * [Total]). Shop scoping is via stock_locations (parts are global;
     * kb/08 §3) — a part counts for a shop when it has a location
     * there.
     */
    public record BackorderRow(long partId, String partNumber,
                               String description, BigDecimal onOrder,
                               BigDecimal unitCost, BigDecimal onHand,
                               String vendorName, BigDecimal totalCost) {}

    public record BackorderSummary(ListGrid.Page<BackorderRow> page,
                                   BigDecimal totalCost) {}

    public record BackorderVendor(long vendorId, String name) {}

    /** Shared shop-scoped derivations for the part-level lists. */
    private static final String SHOP_ON_HAND =
            "(SELECT COALESCE(SUM(m.quantity_change), 0)"
            + " FROM inventory_movements m"
            + " JOIN stock_locations sl2"
            + " ON sl2.stock_location_id = m.stock_location_id"
            + " WHERE m.part_id = p.part_id AND sl2.shop_id = ?)";

    private static final String SHOP_LATEST_COST =
            "COALESCE((SELECT m2.unit_cost FROM inventory_movements m2"
            + " JOIN stock_locations sl2"
            + " ON sl2.stock_location_id = m2.stock_location_id"
            + " WHERE m2.part_id = p.part_id AND sl2.shop_id = ?"
            + " AND m2.unit_cost IS NOT NULL"
            + " ORDER BY m2.occurred_at DESC, m2.movement_id DESC"
            + " LIMIT 1),"
            + " (SELECT vp.last_unit_cost FROM vendor_parts vp"
            + " WHERE vp.part_id = p.part_id"
            + " AND vp.last_unit_cost IS NOT NULL"
            + " ORDER BY vp.updated_at DESC LIMIT 1))";

    private static final String SHOP_VENDOR_NAME =
            "(SELECT v.name FROM vendor_parts vp"
            + " JOIN vendors v ON v.vendor_id = vp.vendor_id"
            + " WHERE vp.part_id = p.part_id"
            + " ORDER BY vp.updated_at DESC LIMIT 1)";

    private static final String SHOP_VENDOR_ID =
            "(SELECT vp.vendor_id FROM vendor_parts vp"
            + " WHERE vp.part_id = p.part_id"
            + " ORDER BY vp.updated_at DESC LIMIT 1)";

    private static final String SHOP_RETAIL_A =
            "(SELECT pp.unit_price FROM part_prices pp"
            + " JOIN price_levels pl ON pl.price_level_id = pp.price_level_id"
            + " WHERE pp.part_id = p.part_id AND pl.shop_id = ?"
            + " AND pl.code = 'A')";

    /** Vendor choices for the backorder vendor filter (legacy cboVendor
     *  was bound from tblVendors; ERRS sources vendors through
     *  vendor_parts, the tblPartsAltVendors mapping). */
    public List<BackorderVendor> backorderVendors() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT DISTINCT vp.vendor_id, v.name"
                + " FROM vendor_parts vp JOIN vendors v"
                + " ON v.vendor_id = vp.vendor_id"
                + " ORDER BY v.name",
                rs -> new BackorderVendor(rs.getLong(1), rs.getString(2))));
    }

    public static List<ListGrid.Column> backorderColumns() {
        return List.of(
                new ListGrid.Column("partNumber", "Part Number", "text",
                        "b.part_number"),
                new ListGrid.Column("description", "Part Description",
                        "text", "b.description"),
                new ListGrid.Column("onOrder", "On Order", "number",
                        "b.reorder_quantity"),
                new ListGrid.Column("unitCost", "Unit Cost", "number",
                        "b.unit_cost"),
                new ListGrid.Column("onHand", "On Hand", "number",
                        "b.on_hand"),
                new ListGrid.Column("vendorName", "Vendor", "text",
                        "b.vendor_name"),
                new ListGrid.Column("totalCost", "Total Cost", "number",
                        "b.reorder_quantity * b.unit_cost"));
    }

    /** Paged backorder list + grand total (legacy GroupFooter
     *  Sum([Total])). Letter range filters are the legacy txtPartsLetter
     *  Between bounds (inclusive string comparison); the legacy
     *  Between-Dates filter has no dated backorder entity in the
     *  derived model and is recorded as unresolved (PARITY report). */
    public BackorderSummary backorderPage(int page, int size,
                                          Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = backorderColumns();
        var sort = ListGrid.sort(form, columns, "partNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "b.part_id");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String vendorParam = form.get("vendor");
        final long vendorArg;
        if (vendorParam != null && !vendorParam.isBlank()) {
            try {
                vendorArg = Long.parseLong(vendorParam.trim());
            } catch (NumberFormatException e) {
                throw new ErrsException.Validation(
                        "vendor: invalid selection");
            }
        } else {
            vendorArg = 0;
        }
        String letterBegin = form.get("letterBegin") == null
                ? "" : form.get("letterBegin").trim();
        String letterEnd = form.get("letterEnd") == null
                ? "" : form.get("letterEnd").trim();
        String base = "SELECT p.part_id, p.part_number, p.description,"
                + " p.reorder_quantity," + SHOP_LATEST_COST
                + " AS unit_cost," + SHOP_ON_HAND + " AS on_hand,"
                + " " + SHOP_VENDOR_ID + " AS vendor_id,"
                + " " + SHOP_VENDOR_NAME + " AS vendor_name"
                + " FROM parts p WHERE p.stock_item = TRUE"
                + " AND p.reorder_quantity >= 1"
                + " AND EXISTS (SELECT 1 FROM stock_locations sl"
                + " WHERE sl.shop_id = ?)";
        String predicate = " FROM (" + base + ") b WHERE 1 = 1"
                + " AND (? = '' OR b.part_number LIKE CONCAT(?, '%')"
                + " OR b.description LIKE CONCAT('%', ?, '%'))"
                + " AND (? = 0 OR b.vendor_id = ?)"
                + " AND (? = '' OR b.part_number >= ?)"
                + " AND (? = '' OR b.part_number <= ?)"
                + filters.sql();
        return db.inTx(conn -> {
            List<Object> args = new ArrayList<>();
            // base: cost(?), on_hand(?), vendor_id(-), vendor_name(-),
            // exists(?) — subquery order of appearance.
            args.add(shopId);
            args.add(shopId);
            args.add(shopId);
            // outer: q x3, vendor x2, letter x4, grid filters.
            java.util.Collections.addAll(args, query, query, query,
                    vendorArg, vendorArg, letterBegin, letterBegin,
                    letterEnd, letterEnd);
            args.addAll(filters.args());
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)"
                    + predicate, rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            BigDecimal grand = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(ROUND(b.reorder_quantity"
                    + " * COALESCE(b.unit_cost, 0), 2)), 0)"
                    + predicate, rs -> rs.getBigDecimal(1),
                    args.toArray());
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<BackorderRow> rows = EngineDb.queryList(conn,
                    "SELECT b.part_id, b.part_number, b.description,"
                    + " b.reorder_quantity, b.unit_cost, b.on_hand,"
                    + " b.vendor_name,"
                    + " b.reorder_quantity * b.unit_cost AS total_cost"
                    + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    rs -> new BackorderRow(rs.getLong(1),
                            rs.getString(2), rs.getString(3),
                            rs.getBigDecimal(4), rs.getBigDecimal(5),
                            rs.getBigDecimal(6), rs.getString(7),
                            rs.getBigDecimal(8)),
                    params.toArray());
            return new BackorderSummary(
                    new ListGrid.Page<>(rows, total, actual, limit),
                    Money.round2(Money.nz(grand)));
        });
    }

    /**
     * One row of the legacy "Current Inventory Worth" view: stock
     * parts with a non-zero derived on hand (legacy qryInventoryWorth
     * filter Stock=1 AND OnHand&lt;&gt;0). Wholesale value = on hand x
     * latest cost; retail value = on hand x price level A; net = the
     * difference. The legacy WholeSale/Retail price sources could not
     * be fully decoded from the corpus (qryInventoryWorthSub SQL is
     * not in the string dump; tblParts carries no wholesale column) —
     * the mapping is recorded in PARITY-ACCOUNTING.md as an open
     * evidence question, not a verified legacy behavior.
     */
    public record WorthRow(long partId, String partNumber,
                           String description, BigDecimal onHand,
                           BigDecimal unitCost, BigDecimal retailPrice,
                           BigDecimal wholesaleValue,
                           BigDecimal retailValue, BigDecimal netValue) {}

    public record WorthSummary(ListGrid.Page<WorthRow> page,
                               BigDecimal wholesaleTotal,
                               BigDecimal retailTotal,
                               BigDecimal netTotal) {}

    public static List<ListGrid.Column> worthColumns() {
        return List.of(
                new ListGrid.Column("partNumber", "Part Number", "text",
                        "b.part_number"),
                new ListGrid.Column("description", "Description", "text",
                        "b.description"),
                new ListGrid.Column("onHand", "On Hand", "number",
                        "b.on_hand"),
                new ListGrid.Column("unitCost", "Unit Cost", "number",
                        "b.unit_cost"),
                new ListGrid.Column("retailPrice", "Retail Price",
                        "number", "b.retail_price"),
                new ListGrid.Column("wholesaleValue", "Wholesale Value",
                        "number",
                        "b.on_hand * COALESCE(b.unit_cost, 0)"),
                new ListGrid.Column("retailValue", "Retail Value",
                        "number",
                        "b.on_hand * COALESCE(b.retail_price, 0)"),
                new ListGrid.Column("netValue", "Net Value", "number",
                        "b.on_hand"
                        + " * (COALESCE(b.retail_price, 0)"
                        + " - COALESCE(b.unit_cost, 0))"));
    }

    /** Paged worth list + the three legacy footer totals (Wholesale
     *  Value / Retail Value / Net Value). Net total = retail total -
     *  wholesale total, so the footer arithmetic always agrees. */
    public WorthSummary worthPage(int page, int size,
                                  Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = worthColumns();
        var sort = ListGrid.sort(form, columns, "partNumber");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "b.part_id");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String letterBegin = form.get("letterBegin") == null
                ? "" : form.get("letterBegin").trim();
        String letterEnd = form.get("letterEnd") == null
                ? "" : form.get("letterEnd").trim();
        String base = "SELECT p.part_id, p.part_number, p.description,"
                + " " + SHOP_ON_HAND + " AS on_hand,"
                + " " + SHOP_LATEST_COST + " AS unit_cost,"
                + " " + SHOP_RETAIL_A + " AS retail_price"
                + " FROM parts p WHERE p.stock_item = TRUE"
                + " AND EXISTS (SELECT 1 FROM stock_locations sl"
                + " WHERE sl.shop_id = ?)";
        String predicate = " FROM (" + base + ") b WHERE b.on_hand <> 0"
                + " AND (? = '' OR b.part_number LIKE CONCAT(?, '%')"
                + " OR b.description LIKE CONCAT('%', ?, '%'))"
                + " AND (? = '' OR b.part_number >= ?)"
                + " AND (? = '' OR b.part_number <= ?)"
                + filters.sql();
        return db.inTx(conn -> {
            List<Object> args = new ArrayList<>();
            // base: on_hand(?), cost(?), retail(?), exists(?).
            args.add(shopId);
            args.add(shopId);
            args.add(shopId);
            args.add(shopId);
            // outer: q x3, letter x4, grid filters.
            java.util.Collections.addAll(args, query, query, query,
                    letterBegin, letterBegin, letterEnd, letterEnd);
            args.addAll(filters.args());
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)"
                    + predicate, rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            Map<String, Object> totals = EngineDb.queryRow(conn,
                    "SELECT COALESCE(SUM(ROUND(b.on_hand"
                    + " * COALESCE(b.unit_cost, 0), 2)), 0) AS wholesale,"
                    + " COALESCE(SUM(ROUND(b.on_hand"
                    + " * COALESCE(b.retail_price, 0), 2)), 0)"
                    + " AS retail" + predicate, args.toArray());
            BigDecimal wholesale = Money.round2(
                    Money.nz((BigDecimal) totals.get("wholesale")));
            BigDecimal retail = Money.round2(
                    Money.nz((BigDecimal) totals.get("retail")));
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<WorthRow> rows = EngineDb.queryList(conn,
                    "SELECT b.part_id, b.part_number, b.description,"
                    + " b.on_hand, b.unit_cost, b.retail_price,"
                    + " b.on_hand * COALESCE(b.unit_cost, 0)"
                    + " AS wholesale_value,"
                    + " b.on_hand * COALESCE(b.retail_price, 0)"
                    + " AS retail_value,"
                    + " b.on_hand * (COALESCE(b.retail_price, 0)"
                    + " - COALESCE(b.unit_cost, 0)) AS net_value"
                    + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    rs -> new WorthRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getBigDecimal(4),
                            rs.getBigDecimal(5), rs.getBigDecimal(6),
                            rs.getBigDecimal(7), rs.getBigDecimal(8),
                            rs.getBigDecimal(9)),
                    params.toArray());
            return new WorthSummary(
                    new ListGrid.Page<>(rows, total, actual, limit),
                    wholesale, retail,
                    Money.round2(retail.subtract(wholesale)));
        });
    }

}
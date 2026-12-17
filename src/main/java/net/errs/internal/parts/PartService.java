package net.errs.internal.parts;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.common.web.ListGrid;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;
import org.springframework.stereotype.Service;

/**
 * Parts master-data module: catalog, aliases, vendor references, kit
 * components, price levels and markup tiers. Plain JDBC reads/writes of
 * master data only — no money is recomputed here; stored prices are
 * validated through {@link Money} and displayed as stored.
 *
 * <p>Stock on hand is DERIVED by summation of inventory_movements
 * (errs_db_2_0 design); this module never stores it.
 */
@Service
public class PartService {

    /** One page of a list query. */
    public record Page<T>(List<T> items, long total, int page, int size) {
        public int pages() {
            return size <= 0 ? 0 : (int) ((total + size - 1) / size);
        }
    }

    public record LevelRow(long priceLevelId, String code, String description) {}

    public record PartRow(long partId, String partNumber, String description,
                          boolean stockItem, BigDecimal minimumQuantity,
                          BigDecimal reorderQuantity, boolean active,
                          BigDecimal onHand, Map<String, BigDecimal> prices) {}

    public record PriceRow(long priceLevelId, String levelCode,
                           BigDecimal unitPrice) {}

    public record AliasRow(long aliasId, String alternateNumber,
                           String aliasKind) {}

    public record VendorPartRow(long vendorPartId, long vendorId,
                                String vendorName, String vendorPartNumber,
                                BigDecimal lastUnitCost) {}

    public record KitRow(long componentPartId, String componentNumber,
                         String componentDescription, BigDecimal quantity) {}

    public record MarkupTierRow(long tierId, BigDecimal costFrom,
                                BigDecimal costTo, BigDecimal markupPercent) {}

    public record MovementRow(long movementId, String occurredAt,
                              String partNumber, String locationCode,
                              BigDecimal quantityChange, String movementKind,
                              BigDecimal unitCost, String reference,
                              String woNumber, String vendorName) {}

    public record PartDetail(long partId, String partNumber,
                             String description, Long categoryId,
                             String categoryName, boolean stockItem,
                             BigDecimal minimumQuantity,
                             BigDecimal reorderQuantity, boolean taxable,
                             boolean active, String notes,
                             List<PriceRow> prices, List<AliasRow> aliases,
                             List<VendorPartRow> vendorParts,
                             List<KitRow> kitComponents,
                             List<MarkupTierRow> markupTiers,
                             List<MovementRow> movements,
                             BigDecimal onHand,
                             String groupId, String groupDescription) {}

    private final EngineDb db;
    private final long shopId;

    public PartService(DataSource dataSource, ShopContext shop) {
        this.db = new EngineDb(dataSource);
        this.shopId = shop.shopId();
    }

    // ---- price levels (shop master data) ----

    public List<LevelRow> priceLevels() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT price_level_id, code, description FROM price_levels"
                + " WHERE shop_id = ? ORDER BY price_level_id",
                rs -> new LevelRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)), shopId));
    }

    // ---- catalog list / detail ----

    /** Alias cross-reference predicate (FIXES-WONEW SUSPECTED: the
     *  catalog list searched only part_number/description although
     *  part_aliases exists). A part matches when its number or ANY of
     *  its aliases (OEM / manufacturer / SKU / shop kinds — the
     *  symmetric tblPartsAlt cross-reference, kb/06 spec rule) matches
     *  the query. EXISTS keeps ONE row per part: no duplicate part
     *  rows when several aliases of the same part match. MySQL and the
     *  portable H2 dialect agree on every construct used here. */
    static String listWhere() {
        return " WHERE (? = '' OR p.part_number = ?"
                + " OR p.part_number LIKE CONCAT(?, '%')"
                + " OR p.description LIKE CONCAT('%', ?, '%')"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND (al.alternate_number = ?"
                + " OR al.alternate_number LIKE ?)))";
    }

    /** Exact-match precedence: exact number/alias hits rank 0, prefix
     *  hits rank 1, NUMBER substring hits rank 2, description-only
     *  hits rank 3; the part number is the deterministic tie breaker
     *  inside a rank. The contains tier splits number from description
     *  so a part number query never ranks a description hit above a
     *  number hit (mirrors WorkOrderViewService.partSearchRank). */
    static String listRank() {
        return " CASE WHEN p.part_number = ?"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number = ?) THEN 0"
                + " WHEN p.part_number LIKE CONCAT(?, '%')"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number LIKE CONCAT(?, '%')) THEN 1"
                + " WHEN p.part_number LIKE CONCAT('%', ?, '%')"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number LIKE CONCAT('%', ?, '%')) THEN 2"
                + " ELSE 3 END";
    }

    /** Query args for {@link #listWhere()} in placeholder order. */
    static Object[] listWhereArgs(String query, String like) {
        return new Object[]{query, query, like, like, query, like};
    }

    /** Rank args for {@link #listRank()} in placeholder order: the
     *  raw query for the exact tiers, the prefix pattern for the
     *  prefix tier, and the contains pattern for the number/alias
     *  substring tier (description-only hits fall to the ELSE tier). */
    static Object[] listRankArgs(String query, String prefixLike,
                                 String containsLike) {
        return new Object[]{query, query, prefixLike, prefixLike,
                containsLike, containsLike};
    }

    public Page<PartRow> list(String q, int page, int size) {
        String query = q == null ? "" : q.trim();
        String like = escapeLike(query);
        int p = Math.max(1, page);
        int s = Math.min(500, Math.max(1, size));
        String where = listWhere();
        Object[] whereArgs = listWhereArgs(query, like);
        Object[] rankArgs = listRankArgs(query, escapeLike(query) + "%",
                "%" + escapeLike(query) + "%");
        return db.inTx(conn -> {
            Long total = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM parts p" + where,
                    rs -> rs.getLong(1), whereArgs);
            List<Object> rowArgs = new ArrayList<>();
            rowArgs.add(shopId); // ON_HAND_SHOP subquery
            java.util.Collections.addAll(rowArgs, whereArgs);
            java.util.Collections.addAll(rowArgs, rankArgs);
            rowArgs.add(s);
            rowArgs.add((long) (p - 1) * s);
            List<PartRow> rows = EngineDb.queryList(conn,
                    "SELECT p.part_id, p.part_number, p.description,"
                    + " p.stock_item, p.minimum_quantity, p.reorder_quantity,"
                    + " p.active, " + ON_HAND_SHOP + " AS on_hand"
                    + " FROM parts p" + where
                    + " ORDER BY " + listRank() + ", p.part_number"
                    + " LIMIT ? OFFSET ?",
                    rs -> new PartRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getBoolean(4),
                            rs.getBigDecimal(5), rs.getBigDecimal(6),
                            rs.getBoolean(7), rs.getBigDecimal(8),
                            Map.of()),
                    rowArgs.toArray());
            Map<Long, Map<String, BigDecimal>> byPart =
                    pricesByPart(conn, rows.stream().map(PartRow::partId)
                            .toList());
            List<PartRow> out = new ArrayList<>();
            for (PartRow r : rows) {
                out.add(new PartRow(r.partId(), r.partNumber(),
                        r.description(), r.stockItem(), r.minimumQuantity(),
                        r.reorderQuantity(), r.active(), r.onHand(),
                        byPart.getOrDefault(r.partId(), Map.of())));
            }
            return new Page<>(out, total == null ? 0 : total, p, s);
        });
    }

    /** One legacy frmPartsSearch result row (vm/shots/partadded.png):
     * datasheet columns plus the detail-panel fields. */
    public record SearchRow(long partId, String partNumber,
            String description, String group, String vendor,
            BigDecimal retailA, BigDecimal retailB, BigDecimal retailC,
            BigDecimal retailD, BigDecimal unitCost, BigDecimal hazard,
            BigDecimal fet, BigDecimal coreDep, String sku,
            String alternateNumber, String alternateSku, String tireSize,
            BigDecimal onHand, BigDecimal onOrder, BigDecimal minQty,
            boolean taxable, String location) {}

    /** Legacy Part Search field set. Empty/missing guards are disabled;
     * beginsWith switches the Part Number field to a prefix match.
     * Year/Make/Model have no ERRS schema source (kb/13 delta) and are
     * ignored here. */
    public List<SearchRow> search(Map<String, String> f,
                                  boolean beginsWith) {
        return searchPage(f, beginsWith, 1, 500).items();
    }

    /** List column definitions are also the SQL whitelist used for sorting and filters. */
    public List<ListGrid.Column> searchColumns() {
        return searchColumns(priceLevels());
    }

    private List<ListGrid.Column> searchColumns(List<LevelRow> levels) {
        String vendor = "COALESCE((SELECT v.name FROM vendor_parts vp"
                + " JOIN vendors v ON v.vendor_id = vp.vendor_id"
                + " WHERE vp.part_id = p.part_id ORDER BY vp.vendor_part_id LIMIT 1), '')";
        String cost = "COALESCE((SELECT vp.last_unit_cost FROM vendor_parts vp"
                + " WHERE vp.part_id = p.part_id ORDER BY vp.vendor_part_id LIMIT 1), 0)";
        String hand = "(SELECT COALESCE(SUM(m.quantity_change),0)"
                + " FROM inventory_movements m JOIN stock_locations sl"
                + " ON sl.stock_location_id = m.stock_location_id"
                + " WHERE m.part_id = p.part_id AND sl.shop_id = " + shopId + ")";
        String location = "COALESCE((SELECT GROUP_CONCAT(sl.code ORDER BY sl.code SEPARATOR ', ')"
                + " FROM stock_locations sl WHERE sl.shop_id = " + shopId
                + " AND (SELECT COALESCE(SUM(m.quantity_change),0) FROM inventory_movements m"
                + " WHERE m.part_id=p.part_id AND m.stock_location_id=sl.stock_location_id) <> 0), '')";
        String onOrder = "(SELECT COALESCE(SUM(l.quantity_ordered),0)"
                + " FROM purchase_order_lines l JOIN purchase_orders po"
                + " ON po.purchase_order_id=l.purchase_order_id WHERE l.part_id=p.part_id"
                + " AND po.shop_id=" + shopId + " AND po.status='ordered')";
        return List.of(
                new ListGrid.Column("partNumber", "Part Number", "text", "p.part_number"),
                new ListGrid.Column("vendor", "Vendor", "text", vendor),
                new ListGrid.Column("description", "Description", "text", "p.description"),
                new ListGrid.Column("groupName", "Group", "text", "COALESCE((SELECT g.description FROM part_groups g"
                        + " WHERE g.group_id=p.group_id AND g.shop_id=" + shopId + " LIMIT 1),'')"),
                new ListGrid.Column("location", "Location", "text", location),
                new ListGrid.Column("onHand", "On Hand", "number", hand),
                new ListGrid.Column("onOrder", "On Order", "number", onOrder),
                new ListGrid.Column("unitCost", "Unit Cost", "number", cost),
                new ListGrid.Column("retailA", "Retail A", "number", priceExpression(levelId(levels,"A"))),
                new ListGrid.Column("coreDep", "Core Deposit", "number", "p.core_charge"),
                new ListGrid.Column("fet", "FET", "number", "p.federal_excise_tax"));
    }

    private static String priceExpression(long level) {
        return "COALESCE((SELECT pp.unit_price FROM part_prices pp"
                + " WHERE pp.part_id=p.part_id AND pp.price_level_id=" + level + "),0)";
    }

    public Page<SearchRow> searchPage(Map<String, String> f,
                                     boolean beginsWith, int page, int size) {
        int limit = Math.max(1, Math.min(500, size));
        List<LevelRow> levels = priceLevels();
        var columns = searchColumns(levels);
        var sort = ListGrid.sort(f, columns, "partNumber");
        var filters = ListGrid.filters(f, columns);
        var expressions = new LinkedHashMap<String,String>();
        for (var col : columns) expressions.put(col.key(), col.sql());
        String order = ListGrid.orderBy(columns, sort, "p.part_id");
        String q = pat(f.get("q"), false);
        String pn = pat(f.get("partNumber"), beginsWith);
        String an = pat(f.get("alternateNumber"), false);
        String sku = pat(f.get("partSku"), false);
        String as = pat(f.get("alternateSku"), false);
        String de = pat(f.get("description"), false);
        String ts = pat(f.get("tireSize"), false);
        String gr = f.get("groupId") == null ? "" : f.get("groupId").trim();
        String rq = f.get("q") == null ? "" : f.get("q").trim();
        // legacy frmOnHand "Limit to Tires" (cboTires) + frmTireQE /
        // frmTireSearchWO tire-size queries: a tires=on flag restricts
        // the list to is_tire parts.
        String tires = isTires(f.get("tires")) ? "on" : "";
        String where = " WHERE (? = '' OR p.part_number LIKE ?"
                + " OR p.description LIKE ?"
                + " OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alternate_number LIKE ?))"
                + " AND (? = '' OR p.part_number LIKE ?)"
                + " AND (? = '' OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alias_kind = 'alternate'"
                + " AND al.alternate_number LIKE ?))"
                + " AND (? = '' OR p.sku LIKE ?)"
                + " AND (? = '' OR EXISTS (SELECT 1 FROM part_aliases al"
                + " WHERE al.part_id = p.part_id"
                + " AND al.alias_kind = 'sku'"
                + " AND al.alternate_number LIKE ?))"
                + " AND (? = '' OR p.description LIKE ?)"
                + " AND (? = '' OR p.tire_size LIKE ?)"
                + " AND (? = '' OR p.is_tire = TRUE)"
                + " AND (? = '' OR p.group_id = ?)";
        Object[] filterArgs = {q, q, q, q, pn, pn, an, an, sku, sku,
                as, as, de, de, ts, ts, tires, gr, gr};

        String predicate = where + filters.sql();
        List<Object> parameters = new ArrayList<>();
        java.util.Collections.addAll(parameters, filterArgs);
        parameters.addAll(filters.args());
        Object[] rankArgs = listRankArgs(rq, escapeLike(rq) + "%",
                "%" + escapeLike(rq) + "%");
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*) FROM parts p" + predicate,
                    rs -> rs.getLong(1), parameters.toArray());
            long total = n == null ? 0 : n;
            int actual = (int)Math.max(1L, Math.min((long)page,
                    Math.max(1L, (total + limit - 1) / limit)));
            List<Object> args = new ArrayList<>(parameters);
            java.util.Collections.addAll(args, rankArgs);
            args.add(limit);
            args.add((long)(actual - 1) * limit);
            // Filter and order candidate keys before LIMIT. For ordinary part
            // number searches expensive display-only expressions run per page.
            String select = "SELECT p.part_id, p.part_number, p.description,"
                    + expressions.get("groupName") + "," + expressions.get("vendor") + ","
                    + expressions.get("retailA") + "," + priceExpression(levelId(levels,"B")) + ","
                    + priceExpression(levelId(levels,"C")) + "," + priceExpression(levelId(levels,"D")) + ","
                    + expressions.get("unitCost") + ",p.hazardous_charge,p.federal_excise_tax,p.core_charge,"
                    + " COALESCE(p.sku,''),"
                    + " COALESCE((SELECT al.alternate_number FROM part_aliases al"
                    + " WHERE al.part_id=p.part_id AND al.alias_kind='alternate' ORDER BY al.alternate_number LIMIT 1),''),"
                    + " COALESCE((SELECT al.alternate_number FROM part_aliases al"
                    + " WHERE al.part_id=p.part_id AND al.alias_kind='sku' ORDER BY al.alternate_number LIMIT 1),''),"
                    + " COALESCE(p.tire_size,'')," + expressions.get("onHand") + ","
                    + expressions.get("onOrder") + ",p.minimum_quantity,p.taxable,"
                    + expressions.get("location");
            List<SearchRow> rows = EngineDb.queryList(conn,
                    select + " FROM (SELECT p.* FROM parts p" + predicate
                    + " ORDER BY " + listRank() + ", " + order
                    + " LIMIT ? OFFSET ?) p ORDER BY " + order,
                    rs -> new SearchRow(rs.getLong(1),rs.getString(2),rs.getString(3),
                            rs.getString(4),rs.getString(5),rs.getBigDecimal(6),
                            rs.getBigDecimal(7),rs.getBigDecimal(8),rs.getBigDecimal(9),
                            rs.getBigDecimal(10),rs.getBigDecimal(11),rs.getBigDecimal(12),
                            rs.getBigDecimal(13),rs.getString(14),rs.getString(15),
                            rs.getString(16),rs.getString(17),rs.getBigDecimal(18),
                            rs.getBigDecimal(19),rs.getBigDecimal(20),rs.getBoolean(21),
                            rs.getString(22)), args.toArray());
            return new Page<>(rows,total,actual,limit);
        });
    }

    private static long levelId(List<LevelRow> levels, String code) {
        for (LevelRow lv : levels) {
            if (lv.code().equals(code)) {
                return lv.priceLevelId();
            }
        }
        return 0;
    }

    private static String pat(String v, boolean prefix) {
        String t = v == null ? "" : v.trim();
        if (t.isEmpty()) {
            return "";
        }
        String escaped = escapeLike(t);
        return prefix ? escaped + "%" : "%" + escaped + "%";
    }

    /** "Limit to Tires" checkbox values (legacy cboTires No/Yes). */
    private static boolean isTires(String v) {
        if (v == null) {
            return false;
        }
        String t = v.trim().toLowerCase(java.util.Locale.ROOT);
        return t.equals("on") || t.equals("1") || t.equals("yes")
                || t.equals("true");
    }

    /** LIKE metacharacters are escaped with the default backslash
     *  escape (MariaDB and H2 agree): a user-typed % or _ must match
     *  literally, not act as a wildcard. */
    private static String escapeLike(String t) {
        return t.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private static final String ON_HAND_SHOP =
            "(SELECT COALESCE(SUM(m.quantity_change), 0)"
            + " FROM inventory_movements m JOIN stock_locations sl"
            + " ON sl.stock_location_id = m.stock_location_id"
            + " WHERE m.part_id = p.part_id AND sl.shop_id = ?)";

    private Map<Long, Map<String, BigDecimal>> pricesByPart(
            Connection conn, List<Long> partIds) throws SQLException {
        Map<Long, Map<String, BigDecimal>> out = new LinkedHashMap<>();
        if (partIds.isEmpty()) {
            return out;
        }
        StringBuilder in = new StringBuilder();
        Object[] args = new Object[partIds.size() + 1];
        args[0] = shopId;
        for (int i = 0; i < partIds.size(); i++) {
            if (i > 0) {
                in.append(", ");
            }
            in.append("?");
            args[i + 1] = partIds.get(i);
        }
        EngineDb.queryList(conn,
                "SELECT pp.part_id, pl.code, pp.unit_price FROM part_prices pp"
                + " JOIN price_levels pl ON pl.price_level_id ="
                + " pp.price_level_id WHERE pl.shop_id = ? AND pp.part_id IN ("
                + in + ") ORDER BY pl.price_level_id",
                rs -> {
                    out.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>())
                       .put(rs.getString(2), rs.getBigDecimal(3));
                    return null;
                },
                args);
        out.values().removeIf(Map::isEmpty);
        return out;
    }

    public PartDetail get(long partId) {
        return db.inTx(conn -> {
            Map<String, Object> p = EngineDb.queryRow(conn,
                    "SELECT p.part_id, p.part_number, p.description,"
                    + " p.category_id, c.name AS category_name,"
                    + " p.stock_item, p.minimum_quantity, p.reorder_quantity,"
                    + " p.taxable, p.active, p.notes, p.group_id,"
                    + " g.description AS group_description"
                    + " FROM parts p LEFT JOIN part_categories c"
                    + " ON c.category_id = p.category_id"
                    + " LEFT JOIN part_groups g ON g.group_id = p.group_id"
                    + " AND g.shop_id = ? WHERE p.part_id = ?",
                    shopId, partId);
            if (p == null) {
                throw new ErrsException.NotFound(
                        "unknown part id " + partId);
            }
            List<PriceRow> prices = EngineDb.queryList(conn,
                    "SELECT pl.price_level_id, pl.code, pp.unit_price"
                    + " FROM price_levels pl LEFT JOIN part_prices pp"
                    + " ON pp.price_level_id = pl.price_level_id"
                    + " AND pp.part_id = ? WHERE pl.shop_id = ?"
                    + " ORDER BY pl.price_level_id",
                    rs -> new PriceRow(rs.getLong(1), rs.getString(2),
                            rs.getBigDecimal(3)), partId, shopId);
            List<AliasRow> aliases = EngineDb.queryList(conn,
                    "SELECT alias_id, alternate_number, alias_kind"
                    + " FROM part_aliases WHERE part_id = ?"
                    + " ORDER BY alternate_number",
                    rs -> new AliasRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3)), partId);
            List<VendorPartRow> vendors = EngineDb.queryList(conn,
                    "SELECT vp.vendor_part_id, vp.vendor_id, v.name,"
                    + " vp.vendor_part_number, vp.last_unit_cost"
                    + " FROM vendor_parts vp JOIN vendors v"
                    + " ON v.vendor_id = vp.vendor_id WHERE vp.part_id = ?"
                    + " ORDER BY v.name, vp.vendor_part_number",
                    rs -> new VendorPartRow(rs.getLong(1), rs.getLong(2),
                            rs.getString(3), rs.getString(4),
                            rs.getBigDecimal(5)), partId);
            List<KitRow> kits = EngineDb.queryList(conn,
                    "SELECT kc.component_part_id, cp.part_number,"
                    + " cp.description, kc.quantity FROM part_kit_components kc"
                    + " JOIN parts cp ON cp.part_id = kc.component_part_id"
                    + " WHERE kc.kit_part_id = ? ORDER BY cp.part_number",
                    rs -> new KitRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getBigDecimal(4)), partId);
            List<MarkupTierRow> tiers = new ArrayList<>();
            Long categoryId = p.get("category_id") == null ? null
                    : ((Number) p.get("category_id")).longValue();
            if (categoryId != null) {
                tiers = EngineDb.queryList(conn,
                        "SELECT tier_id, cost_from, cost_to, markup_percent"
                        + " FROM markup_tiers WHERE category_id = ?"
                        + " ORDER BY cost_from",
                        rs -> new MarkupTierRow(rs.getLong(1),
                                rs.getBigDecimal(2), rs.getBigDecimal(3),
                                rs.getBigDecimal(4)), categoryId);
            }
            List<MovementRow> movements = movements(conn, partId, 200);
            BigDecimal onHand = EngineDb.querySingle(conn,
                    "SELECT COALESCE(SUM(m.quantity_change), 0)"
                    + " FROM inventory_movements m JOIN stock_locations sl"
                    + " ON sl.stock_location_id = m.stock_location_id"
                    + " WHERE m.part_id = ? AND sl.shop_id = ?",
                    rs -> rs.getBigDecimal(1), partId, shopId);
            return new PartDetail(((Number) p.get("part_id")).longValue(),
                    (String) p.get("part_number"),
                    (String) p.get("description"), categoryId,
                    (String) p.get("category_name"),
                    (Boolean) p.get("stock_item"),
                    (BigDecimal) p.get("minimum_quantity"),
                    (BigDecimal) p.get("reorder_quantity"),
                    (Boolean) p.get("taxable"), (Boolean) p.get("active"),
                    (String) p.get("notes"), prices, aliases, vendors, kits,
                    tiers, movements, onHand == null ? BigDecimal.ZERO
                            : onHand,
                    (String) p.get("group_id"),
                    (String) p.get("group_description"));
        });
    }

    /** Inventory movement history for one part (read-only). */
    public List<MovementRow> movements(long partId, int limit) {
        return db.inTx(conn -> movements(conn, partId, limit));
    }

    private List<MovementRow> movements(Connection conn, long partId,
                                        int limit) throws SQLException {
        return EngineDb.queryList(conn,
                "SELECT m.movement_id, m.occurred_at, p.part_number,"
                + " sl.code, m.quantity_change, m.movement_kind, m.unit_cost,"
                + " m.reference, wo.work_order_number, v.name"
                + " FROM inventory_movements m"
                + " JOIN parts p ON p.part_id = m.part_id"
                + " JOIN stock_locations sl"
                + " ON sl.stock_location_id = m.stock_location_id"
                + " LEFT JOIN work_order_parts wop"
                + " ON wop.work_order_part_id = m.work_order_part_id"
                + " LEFT JOIN work_orders wo ON wo.work_order_id ="
                + " wop.work_order_id"
                + " LEFT JOIN purchase_order_lines pol"
                + " ON pol.purchase_order_line_id ="
                + " m.purchase_order_line_id"
                + " LEFT JOIN purchase_orders po"
                + " ON po.purchase_order_id = pol.purchase_order_id"
                + " LEFT JOIN vendors v ON v.vendor_id = po.vendor_id"
                + " WHERE m.part_id = ? AND sl.shop_id = ?"
                + " ORDER BY m.movement_id DESC LIMIT ?",
                rs -> new MovementRow(rs.getLong(1),
                        String.valueOf(rs.getTimestamp(2)),
                        rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getString(6),
                        rs.getBigDecimal(7), rs.getString(8),
                        rs.getString(9), rs.getString(10)),
                partId, shopId, limit);
    }

    // ---- mutations (master data; unique keys enforce idempotency/409) ----

    public record PartRequest(String partNumber, String description,
                              Long categoryId, Boolean stockItem,
                              BigDecimal minimumQuantity,
                              BigDecimal reorderQuantity,
                              Map<String, BigDecimal> prices) {}

    public long create(PartRequest req) {
        validate(req);
        return db.inTx(conn -> {
            Long existing = EngineDb.querySingle(conn,
                    "SELECT part_id FROM parts WHERE part_number = ?",
                    rs -> rs.getLong(1), req.partNumber().trim());
            if (existing != null) {
                throw new ErrsException.Duplicate(
                        "part number already exists: " + req.partNumber());
            }
            if (req.categoryId() != null) {
                requireCategory(conn, req.categoryId());
            }
            long id;
            try {
                id = EngineDb.insertReturnKey(conn,
                        "INSERT INTO parts (part_number, description,"
                        + " category_id, stock_item, minimum_quantity,"
                        + " reorder_quantity) VALUES (?, ?, ?, ?, ?, ?)",
                        req.partNumber().trim(), req.description().trim(),
                        req.categoryId(),
                        req.stockItem() == null || req.stockItem(),
                        req.minimumQuantity(), req.reorderQuantity());
            } catch (SQLException e) {
                throw duplicateOrInvariant("part number", req.partNumber(), e);
            }
            writePrices(conn, id, req.prices());
            return id;
        });
    }

    /** Legacy frmAddPartinLIst minimal quick-create
     *  (fx-wo-inline-part-create): the WO parts grid quick-creates a
     *  part from ONLY number + description + retail price — no
     *  category, no min/reorder, no vendor/group. The price lands on
     *  level "A" (retail). The part is created NON-STOCK on purpose:
     *  a brand-new part has zero on hand and the collection form has
     *  no on-hand field, so the stock-item default would make the
     *  very first WO line add fail the negative-inventory gate
     *  (policy REJECT) — a product delta recorded in the lane
     *  HANDOFF. An existing number throws Duplicate exactly like
     *  create(); callers that treat the number as a suggestion
     *  resolve it first. */
    public long quickCreate(String partNumber, String description,
                            BigDecimal retailPrice) {
        Map<String, BigDecimal> prices = retailPrice == null
                ? null : Map.of("A", retailPrice);
        return create(new PartRequest(partNumber, description, null,
                false, null, null, prices));
    }

    public void update(long partId, PartRequest req) {
        validate(req);
        db.inTx(conn -> {
            requirePart(conn, partId);
            if (req.categoryId() != null) {
                requireCategory(conn, req.categoryId());
            }
            try {
                EngineDb.exec(conn,
                        "UPDATE parts SET part_number = ?, description = ?,"
                        + " category_id = ?, stock_item = ?,"
                        + " minimum_quantity = ?, reorder_quantity = ?"
                        + " WHERE part_id = ?",
                        req.partNumber().trim(), req.description().trim(),
                        req.categoryId(),
                        req.stockItem() == null || req.stockItem(),
                        req.minimumQuantity(), req.reorderQuantity(), partId);
            } catch (SQLException e) {
                throw duplicateOrInvariant("part number", req.partNumber(), e);
            }
            writePrices(conn, partId, req.prices());
            return null;
        });
    }

    private void validate(PartRequest req) {
        if (req == null || req.partNumber() == null
                || req.partNumber().isBlank()) {
            throw new ErrsException.Validation("part number required");
        }
        if (req.description() == null || req.description().isBlank()) {
            throw new ErrsException.Validation("description required");
        }
        // QA F4 width contract: parts.part_number VARCHAR(100),
        // description VARCHAR(500); over-width is a Validation, not a
        // database Invariant.
        cap(req.partNumber().trim(), 100, "part number");
        cap(req.description().trim(), 500, "part description");
        if (req.minimumQuantity() != null
                && req.minimumQuantity().signum() < 0) {
            throw new ErrsException.Validation(
                    "minimum quantity must be >= 0");
        }
        if (req.reorderQuantity() != null
                && req.reorderQuantity().signum() < 0) {
            throw new ErrsException.Validation(
                    "reorder quantity must be >= 0");
        }
        if (req.prices() != null) {
            req.prices().forEach((code, price) -> {
                if (price == null) {
                    throw new ErrsException.Validation(
                            "price for level " + code + " missing");
                }
                Money.parse(price.toPlainString());
                if (price.signum() < 0) {
                    throw new ErrsException.Validation(
                            "price for level " + code + " must be >= 0");
                }
            });
        }
    }

    private void writePrices(Connection conn, long partId,
                             Map<String, BigDecimal> prices)
            throws SQLException {
        if (prices == null || prices.isEmpty()) {
            return;
        }
        for (Map.Entry<String, BigDecimal> e : prices.entrySet()) {
            Long levelId = EngineDb.querySingle(conn,
                    "SELECT price_level_id FROM price_levels"
                    + " WHERE shop_id = ? AND code = ?",
                    rs -> rs.getLong(1), shopId, e.getKey());
            if (levelId == null) {
                throw new ErrsException.Validation(
                        "unknown price level code: " + e.getKey());
            }
            EngineDb.exec(conn,
                    "INSERT INTO part_prices (part_id, price_level_id,"
                    + " unit_price) VALUES (?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE unit_price = VALUES(unit_price)",
                    partId, levelId, e.getValue());
        }
    }

    /** Set (upsert) one price level price for a part. */
    public void setPrice(long partId, String levelCode, BigDecimal price) {
        if (price == null) {
            throw new ErrsException.Validation("price required");
        }
        Money.parse(price.toPlainString());
        if (price.signum() < 0) {
            throw new ErrsException.Validation("price must be >= 0");
        }
        db.inTx(conn -> {
            requirePart(conn, partId);
            writePrices(conn, partId, Map.of(levelCode, price));
            return null;
        });
    }

    // ---- ABCD bulk price update (legacy frmPartsUpdateABCD) ----

    private static final String[] ABCD = {"A", "B", "C", "D"};

    /** One row of the legacy Parts Price Update datasheet. */
    public record AbcdRow(long partId, String partNumber, String description,
                          String groupDescription, String vendorName,
                          BigDecimal lastUnitCost, BigDecimal onHand,
                          BigDecimal priceA, BigDecimal priceB,
                          BigDecimal priceC, BigDecimal priceD) {}

    public List<String> missingPriceLevels() {
        var codes = priceLevels().stream().map(LevelRow::code).toList();
        return java.util.Arrays.stream(ABCD).filter(code -> !codes.contains(code)).toList();
    }

    /** Only create missing levels on explicit setup. Never populate or change part prices. */
    public void setupPriceLevels() {
        db.inTx(conn -> {
            for (String code : ABCD) {
                EngineDb.exec(conn, "INSERT INTO price_levels (shop_id, code, description)"
                        + " SELECT shop_id, ?, ? FROM shops WHERE shop_id = ? AND NOT EXISTS (SELECT 1 FROM price_levels"
                        + " WHERE shop_id = ? AND code = ?)", code, "Price " + code, shopId, shopId, code);
            }
            return null;
        });
    }

    /** Shop price level ids for codes A-D (validated present). */
    private Map<String, Long> abcdLevelIds(Connection conn)
            throws SQLException {
        List<LevelRow> levels = EngineDb.queryList(conn,
                "SELECT price_level_id, code, description FROM price_levels"
                + " WHERE shop_id = ? AND code IN ('A', 'B', 'C', 'D')",
                rs -> new LevelRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)), shopId);
        Map<String, Long> out = new LinkedHashMap<>();
        for (LevelRow l : levels) {
            out.put(l.code(), l.priceLevelId());
        }
        for (String code : ABCD) {
            if (!out.containsKey(code)) {
                throw new ErrsException.Validation(
                        "missing price level " + code);
            }
        }
        return out;
    }

    /**
     * Datasheet for the bulk price update (legacy frmPartsUpdateABCDSub:
     * Part ID / Vendor / Group Description / Part Description / retail
     * prices A-D). Legacy filtered by the part's vendor (tblParts.VedorID);
     * ERRS carries vendor references in vendor_parts, so the vendor filter
     * matches parts referenced by that vendor. Capped at 500 rows like the
     * list pages (legacy relied on the virtual datasheet scroll).
     */
    public List<AbcdRow> abcdRows(Long vendorId, String groupId) {
        String group = groupId == null ? "" : groupId.trim();
        long vendor = vendorId == null ? 0 : vendorId;
        return db.inTx(conn -> {
            Map<String, Long> levels = abcdLevelIds(conn);
            return EngineDb.queryList(conn,
                    "SELECT p.part_id, p.part_number, p.description,"
                    + " COALESCE(g.description, ''), COALESCE(v.name, ''),"
                    + " COALESCE(vp.last_unit_cost, 0),"
                    + " " + ON_HAND_SHOP + ","
                    + " pa.unit_price, pb.unit_price, pc.unit_price,"
                    + " pd.unit_price"
                    + " FROM parts p"
                    + " LEFT JOIN part_groups g ON g.group_id = p.group_id"
                    + " AND g.shop_id = ?"
                    + " LEFT JOIN (SELECT part_id, MIN(vendor_id)"
                    + " AS vendor_id, MIN(last_unit_cost) AS last_unit_cost"
                    + " FROM vendor_parts GROUP BY part_id) vp"
                    + " ON vp.part_id = p.part_id"
                    + " LEFT JOIN vendors v ON v.vendor_id = vp.vendor_id"
                    + " LEFT JOIN part_prices pa ON pa.part_id = p.part_id"
                    + " AND pa.price_level_id = ?"
                    + " LEFT JOIN part_prices pb ON pb.part_id = p.part_id"
                    + " AND pb.price_level_id = ?"
                    + " LEFT JOIN part_prices pc ON pc.part_id = p.part_id"
                    + " AND pc.price_level_id = ?"
                    + " LEFT JOIN part_prices pd ON pd.part_id = p.part_id"
                    + " AND pd.price_level_id = ?"
                    + " WHERE (? = 0 OR EXISTS (SELECT 1 FROM vendor_parts"
                    + " vpf WHERE vpf.part_id = p.part_id"
                    + " AND vpf.vendor_id = ?))"
                    + " AND (? = '' OR p.group_id = ?)"
                    + " ORDER BY p.part_id LIMIT 500",
                    rs -> new AbcdRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getBigDecimal(6),
                            rs.getBigDecimal(7), rs.getBigDecimal(8),
                            rs.getBigDecimal(9), rs.getBigDecimal(10),
                            rs.getBigDecimal(11)),
                    shopId, shopId,
                    levels.get("A"), levels.get("B"),
                    levels.get("C"), levels.get("D"),
                    vendor, vendor, group, group);
        });
    }

    /**
     * Run Update (legacy qryPartsUpdateABCD): apply a percent increase to
     * the PriceA-D tiers of the selected parts. Only existing part_prices
     * rows change; rounded HALF_UP to cents. Null and zero percents leave the tier untouched.
     * Returns the number of price rows updated.
     */
    public int bulkPriceUpdate(List<Long> partIds, BigDecimal[] percents) {
        if (partIds == null || partIds.isEmpty()) {
            throw new ErrsException.Validation("no parts selected for update");
        }
        return db.inTx(conn -> {
            Map<String, Long> levels = abcdLevelIds(conn);
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < partIds.size(); i++) {
                in.append(i > 0 ? ",?" : "?");
            }
            int n = 0;
            for (int t = 0; t < ABCD.length; t++) {
                BigDecimal pct = percents[t];
                if (pct == null || pct.signum() == 0) {
                    continue;
                }
                Object[] args = new Object[partIds.size() + 2];
                if (pct.compareTo(BigDecimal.valueOf(-100)) < 0) {
                    throw new ErrsException.Validation("A price cannot decrease by more than 100%.");
                }
                // Avoid integer division in portable SQL when the input is a whole percent.
                args[0] = BigDecimal.ONE.add(pct.movePointLeft(2));
                for (int i = 0; i < partIds.size(); i++) {
                    args[i + 1] = partIds.get(i);
                }
                args[args.length - 1] = levels.get(ABCD[t]);
                n += execUpdate(conn,
                        "UPDATE part_prices SET unit_price ="
                        + " ROUND(unit_price * ?, 2)"
                        + " WHERE part_id IN (" + in + ")"
                        + " AND price_level_id = ?", args);
            }
            return n;
        });
    }

    // ---- aliases ----

    public long addAlias(long partId, String alternateNumber, String kind) {
        if (alternateNumber == null || alternateNumber.isBlank()) {
            throw new ErrsException.Validation(
                    "alternate number required");
        }
        String alt = cap(alternateNumber.trim(), 120, "alternate number");
        String k = cap(kind == null || kind.isBlank() ? "alternate"
                : kind.trim(), 20, "alias kind");
        return db.inTx(conn -> {
            requirePart(conn, partId);
            Long existing = EngineDb.querySingle(conn,
                    "SELECT alias_id FROM part_aliases"
                    + " WHERE part_id = ? AND alternate_number = ?",
                    rs -> rs.getLong(1), partId, alt);
            if (existing != null) {
                return existing; // idempotent duplicate submission
            }
            try {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO part_aliases (part_id,"
                        + " alternate_number, alias_kind)"
                        + " VALUES (?, ?, ?)", partId, alt, k);
            } catch (SQLException e) {
                Long raced = EngineDb.querySingle(conn,
                        "SELECT alias_id FROM part_aliases"
                        + " WHERE part_id = ? AND alternate_number = ?",
                        rs -> rs.getLong(1), partId, alt);
                if (raced != null) {
                    return raced;
                }
                throw new ErrsException.Invariant(
                        "database failure: " + e.getMessage(), e);
            }
        });
    }

    public void removeAlias(long partId, long aliasId) {
        db.inTx(conn -> {
            int n = execUpdate(conn,
                    "DELETE FROM part_aliases WHERE part_id = ?"
                    + " AND alias_id = ?", partId, aliasId);
            if (n == 0) {
                throw new ErrsException.Validation(
                        "no such alias on part " + partId);
            }
            return null;
        });
    }

    // ---- vendor parts ----

    public long addVendorPart(long partId, long vendorId,
                              String vendorPartNumber,
                              BigDecimal lastUnitCost) {
        if (vendorPartNumber == null || vendorPartNumber.isBlank()) {
            throw new ErrsException.Validation(
                    "vendor part number required");
        }
        if (lastUnitCost != null) {
            Money.parse(lastUnitCost.toPlainString());
            if (lastUnitCost.signum() < 0) {
                throw new ErrsException.Validation(
                        "last unit cost must be >= 0");
            }
        }
        String vpn = cap(vendorPartNumber.trim(), 120,
                "vendor part number");
        return db.inTx(conn -> {
            requirePart(conn, partId);
            Long vendor = EngineDb.querySingle(conn,
                    "SELECT vendor_id FROM vendors WHERE vendor_id = ?",
                    rs -> rs.getLong(1), vendorId);
            if (vendor == null) {
                throw new ErrsException.Validation(
                        "unknown vendor id " + vendorId);
            }
            Long existing = EngineDb.querySingle(conn,
                    "SELECT vendor_part_id FROM vendor_parts"
                    + " WHERE vendor_id = ? AND part_id = ?"
                    + " AND vendor_part_number = ?",
                    rs -> rs.getLong(1), vendorId, partId, vpn);
            if (existing != null) {
                return existing; // idempotent duplicate submission
            }
            try {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO vendor_parts (vendor_id, part_id,"
                        + " vendor_part_number, last_unit_cost, updated_at)"
                        + " VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP(6))",
                        vendorId, partId, vpn, lastUnitCost);
            } catch (SQLException e) {
                Long raced = EngineDb.querySingle(conn,
                        "SELECT vendor_part_id FROM vendor_parts"
                        + " WHERE vendor_id = ? AND part_id = ?"
                        + " AND vendor_part_number = ?",
                        rs -> rs.getLong(1), vendorId, partId, vpn);
                if (raced != null) {
                    return raced;
                }
                throw new ErrsException.Invariant(
                        "database failure: " + e.getMessage(), e);
            }
        });
    }

    public void removeVendorPart(long partId, long vendorPartId) {
        db.inTx(conn -> {
            int n = execUpdate(conn,
                    "DELETE FROM vendor_parts WHERE part_id = ?"
                    + " AND vendor_part_id = ?", partId, vendorPartId);
            if (n == 0) {
                throw new ErrsException.Validation(
                        "no such vendor part on part " + partId);
            }
            return null;
        });
    }

    // ---- kit components ----

    public void addKitComponent(long kitPartId, long componentPartId,
                                BigDecimal quantity) {
        if (quantity == null || quantity.signum() <= 0) {
            throw new ErrsException.Validation(
                    "kit component quantity must be > 0");
        }
        db.inTx(conn -> {
            requirePart(conn, kitPartId);
            requirePart(conn, componentPartId);
            if (kitPartId == componentPartId) {
                throw new ErrsException.Validation(
                        "kit cannot contain itself");
            }
            EngineDb.exec(conn,
                    "INSERT INTO part_kit_components (kit_part_id,"
                    + " component_part_id, quantity) VALUES (?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE quantity = VALUES(quantity)",
                    kitPartId, componentPartId, quantity);
            return null;
        });
    }

    public void removeKitComponent(long kitPartId, long componentPartId) {
        db.inTx(conn -> {
            int n = execUpdate(conn,
                    "DELETE FROM part_kit_components WHERE kit_part_id = ?"
                    + " AND component_part_id = ?", kitPartId, componentPartId);
            if (n == 0) {
                throw new ErrsException.Validation(
                        "no such kit component on part " + kitPartId);
            }
            return null;
        });
    }

    // ---- categories ----

    public record CategoryRow(long categoryId, String code, String name,
                              Long parentCategoryId) {}

    public List<CategoryRow> categories() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT category_id, category_code, name,"
                + " parent_category_id FROM part_categories"
                + " ORDER BY name",
                rs -> new CategoryRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3),
                        rs.getLong(4) == 0 ? null : rs.getLong(4))));
    }

    /** One Part Categories grid row. The parent shows by NAME, never by
     *  database key (docs/shared-list-grid.md: User-visible identifiers). */
    public record CategoryGridRow(long categoryId, String code, String name,
                                  String parentName) {}

    /** Grid columns for the Part Categories list: the column definitions
     *  are also the SQL whitelist used for sorting and filters. */
    public static List<ListGrid.Column> categoryColumns() {
        return List.of(
                new ListGrid.Column("code", "Code", "text",
                        "COALESCE(c.category_code, '')"),
                new ListGrid.Column("name", "Name", "text", "c.name"),
                new ListGrid.Column("parent", "Parent", "text",
                        "COALESCE((SELECT p.name FROM part_categories p"
                        + " WHERE p.category_id = c.parent_category_id),'')"));
    }

    /** Paged category list: COUNT and rows share ONE predicate, sorting
     *  applies before LIMIT, category_id is the unique tie breaker. */
    public ListGrid.Page<CategoryGridRow> categoryPage(int page, int size,
                                                       Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = categoryColumns();
        var sort = ListGrid.sort(form, columns, "name");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "c.category_id");
        String predicate = " WHERE 1=1" + filters.sql();
        List<Object> args = new ArrayList<>(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM part_categories c" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<CategoryGridRow> rows = EngineDb.queryList(conn,
                    "SELECT c.category_id, COALESCE(c.category_code, ''),"
                    + " c.name," + columns.get(2).sql()
                    + " FROM part_categories c" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new CategoryGridRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public long addCategory(String code, String name) {
        if (name == null || name.isBlank()) {
            throw new ErrsException.Validation("category name required");
        }
        String c = code == null || code.isBlank() ? null : code.trim();
        // QA F4 width contract: category_code VARCHAR(100),
        // name VARCHAR(150); overflow is a Validation, not a
        // database Invariant.
        cap(c, 100, "category code");
        cap(name.trim(), 150, "category name");
        return db.inTx(conn -> {
            if (c != null) {
                Long existing = EngineDb.querySingle(conn,
                        "SELECT category_id FROM part_categories"
                        + " WHERE category_code = ?", rs -> rs.getLong(1), c);
                if (existing != null) {
                    throw new ErrsException.Duplicate(
                            "category code already exists: " + c);
                }
            }
            try {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO part_categories (category_code, name)"
                        + " VALUES (?, ?)", c, name.trim());
            } catch (SQLException e) {
                throw duplicateOrInvariant("category code", c, e);
            }
        });
    }

    // ---- form option lists ----

    public record VendorOption(long vendorId, String name) {}

    public record PartOption(long partId, String partNumber,
                             String description) {}

    public List<VendorOption> vendorOptions() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT vendor_id, name FROM vendors WHERE active = TRUE"
                + " ORDER BY name",
                rs -> new VendorOption(rs.getLong(1), rs.getString(2))));
    }

    /** A linked stock item must never fall back to another part. */
    public List<PartOption> stockOptions(Long partId, String query) {
        String sql = "SELECT part_id, part_number, description FROM parts WHERE stock_item = TRUE";
        if (partId != null) {
            return db.inTx(conn -> EngineDb.queryList(conn, sql + " AND part_id = ?",
                    rs -> new PartOption(rs.getLong(1), rs.getString(2), rs.getString(3)), partId));
        }
        String pattern = "%" + query + "%";
        return db.inTx(conn -> EngineDb.queryList(conn, sql
                + " AND (part_number LIKE ? OR description LIKE ?)"
                + " ORDER BY CASE WHEN part_number = ? THEN 0 ELSE 1 END, part_number, part_id LIMIT 100",
                rs -> new PartOption(rs.getLong(1), rs.getString(2), rs.getString(3)),
                pattern, pattern, query));
    }

    public List<PartOption> componentOptions(long kitId, String query) {
        String sql = "SELECT part_id, part_number, description FROM parts WHERE part_id <> ?";
        if (query.isEmpty()) {
            return db.inTx(conn -> EngineDb.queryList(conn, sql + " ORDER BY part_number, part_id LIMIT 100",
                    rs -> new PartOption(rs.getLong(1), rs.getString(2), rs.getString(3)), kitId));
        }
        String pattern = "%" + query + "%";
        return db.inTx(conn -> EngineDb.queryList(conn, sql
                + " AND (part_number LIKE ? OR description LIKE ?)"
                + " ORDER BY CASE WHEN part_number = ? THEN 0 ELSE 1 END, part_number, part_id LIMIT 100",
                rs -> new PartOption(rs.getLong(1), rs.getString(2), rs.getString(3)),
                kitId, pattern, pattern, query));
    }

    public List<PartOption> partOptions() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT part_id, part_number, description FROM parts"
                + " ORDER BY part_number LIMIT 2000",
                rs -> new PartOption(rs.getLong(1), rs.getString(2),
                        rs.getString(3))));
    }

    // ---- helpers ----

    private static void requirePart(Connection conn, long partId)
            throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM parts WHERE part_id = ?",
                rs -> rs.getLong(1), partId);
        if (n == null || n == 0) {
            throw new ErrsException.Validation("unknown part id " + partId);
        }
    }

    /** FK edge check (FIXES-FK): parts.category_id -> part_categories
     *  is validated before insert so a dangling ref is a 400, never a
     *  fk_parts_category Invariant 500. */
    private static void requireCategory(Connection conn, long categoryId)
            throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM part_categories WHERE category_id = ?",
                rs -> rs.getLong(1), categoryId);
        if (n == null || n == 0) {
            throw new ErrsException.Validation(
                    "unknown category id " + categoryId);
        }
    }

    /** UPDATE/DELETE returning affected-row count (EngineDb is shared). */
    private static int execUpdate(Connection conn, String sql,
                                  Object... args) throws SQLException {
        try (java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps.executeUpdate();
        }
    }

    /** QA F4 width contract: exactly-at-width is accepted; over-width
     *  is a Validation (MariaDB strict mode would raise Invariant). */
    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    /** A unique-key violation (1062 on MariaDB, 23505 on H2) is a
     *  Duplicate; anything else is Invariant. */
    public static ErrsException duplicateOrInvariant(String what, String value,
                                              SQLException e) {
        if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
            throw new ErrsException.Duplicate(what + " already exists: "
                    + value);
        }
        return new ErrsException.Invariant(what + " write failed", e);
    }
}
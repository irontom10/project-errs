package net.errs.internal.reports.inventory;

import java.time.LocalDate;
import java.util.List;
import net.errs.engine.ErrsException;

/**
 * Shared SQL fragments and parameter helpers for the Parts-Inventory
 * report families.
 *
 * <p>Schema facts these fragments encode (errs_db_2):
 * <ul>
 *   <li>{@code parts} is a global catalog (no shop_id); shop isolation
 *       comes from joining shop-scoped tables (stock_locations,
 *       price_levels, purchase_orders, work_orders).</li>
 *   <li>On hand is DERIVED by summing {@code inventory_movements}.</li>
 *   <li>Retail price is price level code {@code 'A'} of the running
 *       shop (levels A/B/C/D per shop).</li>
 * </ul>
 *
 * <p>Parameter discipline: every fragment appends its {@code ?}
 * placeholders to the SQL in a fixed textual order; callers must add
 * the matching parameters to the args list in that same order. The
 * count query wraps the base query ({@code SELECT COUNT(*) FROM
 * (<base>) rc}) so both consume the identical parameter list.
 */
final class InvSql {

    private InvSql() {}

    /** Derived on hand for part alias {@code p}, shop-scoped. 1 param. */
    static String onHand(String p) {
        return "(SELECT COALESCE(SUM(im.quantity_change), 0)"
                + " FROM inventory_movements im"
                + " JOIN stock_locations sl"
                + " ON sl.stock_location_id = im.stock_location_id"
                + " WHERE im.part_id = " + p + ".part_id"
                + " AND sl.shop_id = ?)";
    }

    /** True when the part has any movement in a shop location. 1 param. */
    static String hasShopMovements(String p) {
        return "(EXISTS (SELECT 1 FROM inventory_movements im"
                + " JOIN stock_locations sl"
                + " ON sl.stock_location_id = im.stock_location_id"
                + " WHERE im.part_id = " + p + ".part_id"
                + " AND sl.shop_id = ?))";
    }

    /** Price-level-A unit price for part alias {@code p}. 1 param. */
    static String priceA(String p) {
        return "(SELECT pp.unit_price FROM part_prices pp"
                + " JOIN price_levels pl"
                + " ON pl.price_level_id = pp.price_level_id"
                + " WHERE pp.part_id = " + p + ".part_id"
                + " AND pl.shop_id = ? AND pl.code = 'A')";
    }

    /** Latest known unit cost for part alias {@code p}. 1 param. */
    static String lastCost(String p) {
        return "(SELECT im.unit_cost FROM inventory_movements im"
                + " JOIN stock_locations sl"
                + " ON sl.stock_location_id = im.stock_location_id"
                + " WHERE im.part_id = " + p + ".part_id AND sl.shop_id = ?"
                + " AND im.unit_cost IS NOT NULL"
                + " ORDER BY im.occurred_at DESC, im.movement_id DESC"
                + " LIMIT 1)";
    }

    /**
     * Open (not yet received) quantity on ordered/partial/draft POs for
     * part alias {@code p}, shop-scoped. 1 param.
     */
    static String onOrder(String p) {
        return "(SELECT COALESCE(SUM(pol.quantity_ordered"
                + " - COALESCE(rc.received, 0)), 0)"
                + " FROM purchase_order_lines pol"
                + " JOIN purchase_orders po"
                + " ON po.purchase_order_id = pol.purchase_order_id"
                + " LEFT JOIN (SELECT purchase_order_line_id,"
                + " SUM(quantity_change) AS received"
                + " FROM inventory_movements"
                + " WHERE movement_kind = 'receipt'"
                + " GROUP BY purchase_order_line_id) rc"
                + " ON rc.purchase_order_line_id = pol.purchase_order_line_id"
                + " WHERE po.shop_id = ?"
                + " AND po.status IN ('draft', 'ordered', 'partial')"
                + " AND pol.part_id = " + p + ".part_id)";
    }

    /** Category name for part alias {@code p} (NULL-safe). */
    static String categoryName() {
        return "COALESCE(pc.name, '')";
    }

    /**
     * Append a datetime column date-range predicate (inclusive end day)
     * and its parameters. {@code from} binds as-is; {@code to} binds as
     * to+1day with {@code <} so the whole end day is included.
     */
    static String dateClause(String col, LocalDate from, LocalDate to,
                             List<Object> args) {
        StringBuilder sb = new StringBuilder();
        if (from != null) {
            sb.append(" AND ").append(col).append(" >= ?");
            args.add(from);
        }
        if (to != null) {
            sb.append(" AND ").append(col).append(" < ?");
            args.add(to.plusDays(1));
        }
        return sb.toString();
    }

    /** Append a text-equality-or-LIKE search predicate. 1 param. */
    static String searchClause(String col, String q, List<Object> args) {
        if (q == null || q.isBlank()) return "";
        String like = "%" + q.trim() + "%";
        args.add(like);
        return " AND (" + col + " LIKE ?)";
    }

    /**
     * Append a LIKE search over several columns (OR across columns, one
     * parameter per column, in the given order).
     */
    static String searchClauseAny(String[] cols, String q,
            List<Object> args) {
        if (q == null || q.isBlank()) return "";
        String like = "%" + q.trim() + "%";
        StringBuilder sb = new StringBuilder(" AND (");
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) sb.append(" OR ");
            sb.append(cols[i]).append(" LIKE ?");
            args.add(like);
        }
        return sb.append(")").toString();
    }

    /** Null-safe string form of a filter value. */
    static String str(Object v) {
        return v == null ? null : v.toString();
    }

    /** Parse a filter value as a long id; blank/null -> null. */
    static Long longFilter(List<Object> args, Object val) {
        if (val == null) return null;
        String s = val.toString().trim();
        if (s.isEmpty()) return null;
        try {
            long v = Long.parseLong(s);
            args.add(v);
            return v;
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "invalid numeric filter value: " + s);
        }
    }

    /**
     * Parse a filter value as a long id when numeric; otherwise null so
     * the caller can fall back to a text search. Does not touch args.
     */
    static Long tryLong(Object val) {
        if (val == null) return null;
        String s = val.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parse a filter value as an int (defaults when blank/invalid). */
    static int intFilter(Object val, int def) {
        if (val == null) return def;
        try {
            return Integer.parseInt(val.toString().trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "invalid integer filter value: " + val);
        }
    }

    /** Count query consuming the same parameters as the base query. */
    static String countOf(String baseQuery) {
        return "SELECT COUNT(*) FROM (" + baseQuery + ") report_count";
    }
}
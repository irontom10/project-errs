package net.errs.internal.reports.vehicle;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import net.errs.engine.ErrsException;

/**
 * Shared SQL fragments and parameter helpers for the Vehicle report
 * families (legacy tblVehicles → errs_db_2 {@code assets}).
 *
 * <p>Schema facts these fragments encode (errs_db_2):
 * <ul>
 *   <li>{@code assets} is a global table (no shop_id); shop isolation
 *       comes from {@code work_orders.shop_id} — a vehicle is in scope
 *       for the running shop when it has at least one work order there,
 *       mirroring the legacy single-shop install.</li>
 *   <li>Ownership is via {@code asset_customer_links}
 *       (relationship_kind='owner', optional valid_from/valid_until
 *       window). The current owner is the latest link, preferring
 *       non-expired ones.</li>
 *   <li>ZIP/city come from the customer's billing address
 *       ({@code customer_addresses.address_kind='billing'}); the phone
 *       from the primary {@code customer_contacts} row.</li>
 *   <li>Legacy {@code tblVehicles.AirCond} and {@code DriveAxel} have
 *       no migrated column on {@code assets}; the targeting family's
 *       air/axle filters match against {@code assets.notes} free text.
 *       Documented gap — see VehicleTargetingReport.</li>
 * </ul>
 *
 * <p>Parameter discipline: every fragment appends its {@code ?}
 * placeholders to the SQL in a fixed textual order; callers must add
 * the matching parameters to the args list in that same order. The
 * count query wraps the base query ({@code SELECT COUNT(*) FROM
 * (<base>) report_count}) so both consume the identical parameter list.
 */
final class VehSql {

    private VehSql() {}

    /** Filter values treated as true/false for boolean-ish filters. */
    static final Set<String> TRUE_VALUES = Set.of("1", "y", "yes", "true");
    static final Set<String> FALSE_VALUES = Set.of("0", "n", "no", "false");

    /**
     * Current-owner join for asset alias {@code p}: the latest owner
     * link (non-expired preferred), or NULL when the asset has no
     * owner link. 0 params.
     */
    static String ownerJoin(String p) {
        return "LEFT JOIN asset_customer_links acl ON acl.link_id = ("
                + "SELECT acl2.link_id FROM asset_customer_links acl2"
                + " WHERE acl2.asset_id = " + p + ".asset_id"
                + " AND acl2.relationship_kind = 'owner'"
                + " ORDER BY (acl2.valid_until IS NOT NULL"
                + "           AND acl2.valid_until < CURDATE()) ASC,"
                + "          acl2.valid_from IS NULL ASC,"
                + "          acl2.valid_from DESC, acl2.link_id DESC"
                + " LIMIT 1)";
    }

    /** Customer join for the owner-link alias {@code acl}. 0 params. */
    static String ownerCustomerJoin() {
        return "LEFT JOIN customers c ON c.customer_id = acl.customer_id";
    }

    /** Legacy "Year Make Model" label for asset alias {@code p}. */
    static String vehicleName(String p) {
        return "TRIM(CONCAT(COALESCE(" + p + ".model_year, 0), ' ', "
                + "COALESCE(" + p + ".manufacturer, ''), ' ', "
                + "COALESCE(" + p + ".model, '')))";
    }

    /** Customer display name for customer alias {@code p}. */
    static String customerName(String p) {
        return "TRIM(CONCAT(COALESCE(" + p + ".company_name, ''), ' ', "
                + "COALESCE(" + p + ".first_name, ''), ' ', "
                + "COALESCE(" + p + ".last_name, '')))";
    }

    /** Billing-address column for customer alias {@code p} (NULL-safe). */
    static String billingAddress(String p, String col) {
        return "(SELECT ca." + col + " FROM customer_addresses ca"
                + " WHERE ca.customer_id = " + p + ".customer_id"
                + " AND ca.address_kind = 'billing'"
                + " ORDER BY ca.address_id LIMIT 1)";
    }

    /** Primary contact phone for customer alias {@code p} (NULL-safe). */
    static String primaryPhone(String p) {
        return "(SELECT cc.phone FROM customer_contacts cc"
                + " WHERE cc.customer_id = " + p + ".customer_id"
                + " ORDER BY cc.is_primary DESC, cc.contact_id LIMIT 1)";
    }

    /**
     * Last completed work order date for asset alias {@code p} in the
     * running shop (NULL when never completed). 1 param (shop id).
     */
    static String lastServiceOn(String p) {
        return "(SELECT MAX(w2.completed_at) FROM work_orders w2"
                + " WHERE w2.asset_id = " + p + ".asset_id"
                + " AND w2.shop_id = ?)";
    }

    /**
     * Latest known odometer for asset alias {@code p} in the running
     * shop (NULL when unknown). 1 param (shop id).
     */
    static String lastOdometer(String p) {
        return "(SELECT w3.odometer_out FROM work_orders w3"
                + " WHERE w3.asset_id = " + p + ".asset_id"
                + " AND w3.shop_id = ? AND w3.odometer_out IS NOT NULL"
                + " ORDER BY w3.completed_at DESC, w3.work_order_id DESC"
                + " LIMIT 1)";
    }

    /** True when the asset has any work order in the shop. 1 param. */
    static String hasShopWo(String p) {
        return "(EXISTS (SELECT 1 FROM work_orders w4"
                + " WHERE w4.asset_id = " + p + ".asset_id"
                + " AND w4.shop_id = ?))";
    }

    /**
     * Append an inclusive date-range predicate (columns are DATE or
     * cast to DATE) and its parameters in from-then-to order.
     */
    static String dateRange(String col, LocalDate from, LocalDate to,
                            List<Object> args) {
        StringBuilder sb = new StringBuilder();
        if (from != null) {
            sb.append(" AND ").append(col).append(" >= ?");
            args.add(from);
        }
        if (to != null) {
            sb.append(" AND ").append(col).append(" <= ?");
            args.add(to);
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

    /** Parse a filter value as a date; blank/null -> null. */
    static LocalDate dateFilter(List<Object> args, Object val,
            String label) {
        if (val == null) return null;
        String s = val.toString().trim();
        if (s.isEmpty()) return null;
        try {
            LocalDate d = LocalDate.parse(s);
            args.add(d);
            return d;
        } catch (DateTimeParseException e) {
            throw new ErrsException.Validation(
                    "invalid date filter '" + label + "': " + s);
        }
    }

    /** Count query consuming the same parameters as the base query. */
    static String countOf(String baseQuery) {
        return "SELECT COUNT(*) FROM (" + baseQuery + ") report_count";
    }
}

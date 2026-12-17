package net.errs.internal.reports.marketing;

import java.time.LocalDate;
import java.util.List;
import net.errs.engine.ErrsException;

/**
 * Shared SQL fragments and parameter helpers for the Marketing report
 * families (Profit Producer).
 *
 * <p>Package-private for the Marketing families; the Customer Reports
 * selector (frmCustomerReports 1-1 remake) reuses the
 * primary-address join and id-or-name parsing, so those members are
 * public. Schema facts these fragments encode (errs_db_2):
 * <ul>
 *   <li>{@code customers} is global (no shop_id); shop isolation for
 *       marketing audiences comes from joining shop-scoped
 *       {@code work_orders} (completed-WO profit targeting) and
 *       {@code invoices}.</li>
 *   <li>Vehicles are {@code assets} (asset_kind 'vehicle'); the
 *       shop-scoped link is the latest completed work order's
 *       {@code asset_id}.</li>
 * </ul>
 *
 * <p>Parameter discipline mirrors {@code InvSql}: every fragment appends
 * its {@code ?} placeholders to the SQL in fixed textual order; callers
 * add matching parameters to the args list in that same order. The count
 * query wraps the base query so both consume identical parameters.
 */
public final class MktSql {

    private MktSql() {}

    /** Null-safe trimmed string form of a filter value. */
    static String str(Object v) {
        return v == null ? null : v.toString().trim();
    }

    /**
     * Append a datetime/date column range predicate (inclusive end day)
     * and its parameters. {@code to} binds as to+1day with {@code <} so
     * the whole end day is included.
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

    /**
     * Append a customer filter: numeric value matches customer_id,
     * otherwise a LIKE search across company/first/last name.
     */
    static String customerFilter(String alias, Object val,
                                 List<Object> args) {
        String v = str(val);
        if (v == null || v.isEmpty()) return "";
        Long id = tryLong(v);
        if (id != null) {
            args.add(id);
            return " AND " + alias + ".customer_id = ?";
        }
        String like = "%" + v + "%";
        args.add(like);
        args.add(like);
        args.add(like);
        return " AND (COALESCE(" + alias + ".company_name, '') LIKE ?"
                + " OR COALESCE(" + alias + ".first_name, '') LIKE ?"
                + " OR COALESCE(" + alias + ".last_name, '') LIKE ?)";
    }

    /**
     * Validate a filter against a fixed value set (case-insensitive);
     * blank/absent yields the default; anything else raises Validation
     * (mapped to 400 by GlobalExceptionHandler).
     */
    static String enumFilter(Object val, String def, String... allowed) {
        String v = str(val);
        if (v == null || v.isEmpty()) return def;
        for (String a : allowed) {
            if (a.equalsIgnoreCase(v)) return a;
        }
        throw new ErrsException.Validation(
                "invalid filter value: " + val);
    }

    /** Parse a filter value as a long id; non-numeric returns null. */
    public static Long tryLong(Object val) {
        if (val == null) return null;
        String s = val.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Count query consuming the same parameters as the base query. */
    static String countOf(String baseQuery) {
        return "SELECT COUNT(*) FROM (" + baseQuery + ") report_count";
    }

    /**
     * Primary-contact and primary-address JOIN fragments (aliases
     * {@code cc} / {@code ca}), selecting exactly one row per customer
     * so the joins never fan out.
     *
     * <p>Schema facts (errs_db_2 DESCRIBE): {@code is_primary} exists
     * ONLY on {@code customer_contacts}; {@code customer_addresses}
     * has NO primary flag (live audit: "Unknown column
     * 'ca.is_primary' in 'ON'"). The faithful equivalents: the
     * contact marked primary wins, else the oldest contact; the
     * billing address wins, else the oldest address
     * ({@code address_kind} is 'billing'/'service' — mailing lists
     * want the billing address of record). Deterministic ties keep
     * row counts exact.
     */
    public static String primaryContactAddressJoins() {
        return """
                 LEFT JOIN customer_contacts cc ON cc.contact_id = (
                     SELECT p.contact_id FROM customer_contacts p
                      WHERE p.customer_id = c.customer_id
                      ORDER BY p.is_primary DESC, p.contact_id ASC
                      LIMIT 1)
                 LEFT JOIN customer_addresses ca ON ca.address_id = (
                     SELECT p.address_id FROM customer_addresses p
                      WHERE p.customer_id = c.customer_id
                      ORDER BY (p.address_kind = 'billing') DESC,
                            p.address_id ASC
                      LIMIT 1)""";
    }

    /** Composed customer display name (NULL-safe), SQL expression. */
    static String customerNameExpr(String alias) {
        return "TRIM(CONCAT(COALESCE(" + alias + ".company_name, ''), ' ',"
                + " COALESCE(" + alias + ".first_name, ''), ' ',"
                + " COALESCE(" + alias + ".last_name, '')))";
    }
}
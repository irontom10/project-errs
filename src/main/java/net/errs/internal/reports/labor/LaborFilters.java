package net.errs.internal.reports.labor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import net.errs.engine.ErrsException;

/**
 * Shared filter plumbing for the Labor-Employee report families.
 *
 * <p>Schema note: {@code employees} and {@code time_entries} carry no
 * shop_id; shop isolation for labor reporting is enforced through the
 * {@code work_orders.shop_id} join on every WO-related report.
 */
final class LaborFilters {

    /** Employee display-name SQL expression (table alias {@code e}). */
    static final String EMPLOYEE_NAME =
            "TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
            + " COALESCE(e.last_name, '')))";

    private LaborFilters() {}

    /** Optional string filter value, trimmed; null when absent/blank. */
    static String str(Map<String, Object> filters, String key) {
        Object v = filters.get(key);
        if (v == null) return null;
        String s = v.toString().trim();
        return s.isEmpty() ? null : s;
    }

    /** Optional numeric filter value; 400 on malformed input. */
    static Long num(Map<String, Object> filters, String key) {
        String s = str(filters, key);
        if (s == null) return null;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "filter " + key + " must be numeric: " + s);
        }
    }

    /**
     * Append an inclusive {@code [from, to]} date-range clause for a
     * datetime column: {@code col >= from AND col < to+1day}.
     */
    static void dateClause(StringBuilder where, List<Object> params,
                           String col, LocalDate from, LocalDate to) {
        if (from != null) {
            where.append(" AND ").append(col).append(" >= ?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND ").append(col).append(" < ?");
            params.add(to.plusDays(1));
        }
    }
}

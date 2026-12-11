package net.errs.internal.reports.system;

import java.time.LocalDate;
import java.util.List;
import net.errs.engine.ErrsException;

/**
 * Shared SQL fragments and parameter helpers for the System report
 * families. Same discipline as {@code InvSql}/{@code MktSql}: fragments
 * append {@code ?} placeholders in fixed textual order; callers add
 * matching parameters in that same order; count queries wrap the base
 * query so both consume identical parameters.
 */
final class SysSql {

    private SysSql() {}

    /** Null-safe trimmed string form of a filter value. */
    static String str(Object v) {
        return v == null ? null : v.toString().trim();
    }

    /**
     * Append a datetime column range predicate whose end bound is the
     * start of {@code to.plusDays(1)} (inclusive end day).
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
        throw new ErrsException.Validation("invalid filter value: " + val);
    }

    /** Count query consuming the same parameters as the base query. */
    static String countOf(String baseQuery) {
        return "SELECT COUNT(*) FROM (" + baseQuery + ") report_count";
    }
}
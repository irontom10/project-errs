package net.errs.internal.reports.banking;

import java.util.List;
import net.errs.engine.ErrsException;

/** Shared filter helpers for the banking report family (400 on
 *  malformed input, inclusive DATE ranges). */
final class BankingReportFilters {

    private BankingReportFilters() {}

    static long id(Object value, String name) {
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "filter " + name + " must be numeric: " + value);
        }
    }

    static void dateRange(StringBuilder where, List<Object> args,
            String column, java.time.LocalDate from,
            java.time.LocalDate to) {
        if (from != null) {
            where.append(" AND ").append(column).append(" >= ?");
            args.add(from);
        }
        if (to != null) {
            where.append(" AND ").append(column).append(" <= ?");
            args.add(to);
        }
    }
}

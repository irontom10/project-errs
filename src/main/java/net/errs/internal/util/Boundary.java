package net.errs.internal.util;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import net.errs.engine.ErrsException;
import net.errs.engine.Money;

/** API/form boundary parsing helpers (CONVENTIONS §4): malformed input
 *  is {@link ErrsException.Validation} (400) at the edge, never a raw
 *  parse exception leaking as 500. Field labels identify the offending
 *  input. Mirrors the guards ApModuleService already enforces. */
public final class Boundary {

    private Boundary() {
    }

    /** Trimmed text; null when absent or blank. */
    public static String text(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /** Required text with a labelled message. */
    public static String requiredText(Object v, String field) {
        String s = text(v);
        if (s == null) {
            throw new ErrsException.Validation(field + " required");
        }
        return s;
    }

    /** Monetary value (Money.parse: rejects null/blank/malformed). */
    public static BigDecimal money(Object v, String field) {
        try {
            return Money.parse(v == null ? null : String.valueOf(v));
        } catch (ErrsException.Validation e) {
            throw new ErrsException.Validation(
                    field + ": " + e.getMessage());
        }
    }

    /** Monetary value; null when absent or blank (optional fields). */
    public static BigDecimal moneyOrNull(Object v, String field) {
        String s = text(v);
        return s == null ? null : money(s, field);
    }

    /** Numeric id (Number or numeric string); labelled on bad input. */
    public static long id(Object v, String field) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = text(v);
        if (s == null) {
            throw new ErrsException.Validation(field + " required");
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + s);
        }
    }

    /** Numeric id; null when absent or blank (optional fields). */
    public static Long idOrNull(Object v, String field) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = text(v);
        if (s == null) {
            return null;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    field + " must be numeric: " + s);
        }
    }

    /** Date-only value; null when absent. */
    public static LocalDate date(Object v, String field) {
        String s = text(v);
        if (s == null) {
            return null;
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw new ErrsException.Validation(
                    field + ": invalid date (expected YYYY-MM-DD): " + s);
        }
    }

    /** Inclusive [from, to] date range: an inverted range is a 400,
     *  the contract ListGrid.filters enforces for grid column ranges
     *  and QA-OFFICE F1 established for page-level from/to pairs
     *  (matrix P9) — never a silently empty page. Null bounds are
     *  open-ended and skip the check. */
    public static void dateRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ErrsException.Validation("from: start exceeds end");
        }
    }

    /** Date or full datetime (date = midnight); null when absent. */
    public static LocalDateTime dateTime(Object v, String field) {
        String s = text(v);
        if (s == null) {
            return null;
        }
        try {
            if (s.contains("T") || s.contains(" ")) {
                return LocalDateTime.parse(s.replace(' ', 'T'));
            }
            return LocalDate.parse(s).atStartOfDay();
        } catch (DateTimeParseException e) {
            throw new ErrsException.Validation(field
                    + ": invalid date/datetime (expected YYYY-MM-DD): "
                    + s);
        }
    }

    /** Date/datetime that must be present (required fields). */
    public static LocalDateTime requiredDateTime(Object v, String field) {
        LocalDateTime dt = dateTime(v, field);
        if (dt == null) {
            throw new ErrsException.Validation(field + " required");
        }
        return dt;
    }
}

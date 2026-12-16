package net.errs.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Deterministic monetary arithmetic for the ERRS transaction engine.
 *
 * <p>All stored money is DECIMAL(19,2)/(19,4) in MariaDB. Engine policy
 * (kb/08-implementation-spec.md, T1/T2):
 * <ul>
 *   <li>line amounts and taxes round HALF-UP to 2 decimal places;</li>
 *   <li>intermediate products keep full precision and round once, at the
 *       line level (never re-round a rounded value);</li>
 *   <li>summation is exact (BigDecimal add), no accumulated error.</li>
 * </ul>
 *
 * <p>This class is immutable and stateless; safe for concurrent use.
 */
public final class Money {

    public static final int SCALE = 2;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    private Money() {}

    /** Round to stored money scale, HALF_UP. */
    public static BigDecimal round2(BigDecimal v) {
        return v.setScale(SCALE, ROUNDING);
    }

    /** Product of hours x rate (or qty x price), rounded once HALF_UP. */
    public static BigDecimal product(BigDecimal a, BigDecimal b) {
        return round2(a.multiply(b));
    }

    /** Exact sum; caller rounds if a stored-scale result is needed. */
    public static BigDecimal sum(BigDecimal... values) {
        BigDecimal s = BigDecimal.ZERO;
        for (BigDecimal v : values) {
            if (v != null) s = s.add(v);
        }
        return s;
    }

    /** DECIMAL(precision, scale) entry width check: rounds HALF_UP to
     *  the column scale (matching MariaDB's insert-time rounding), then
     *  rejects values whose integer part would overflow the column.
     *  Returns the rounded value for the caller to store. QA F4:
     *  exactly-at-width is accepted; overflow is a Validation (a
     *  caller error), never a database Invariant. */
    public static BigDecimal fitWidth(BigDecimal v, int precision,
                                      int scale, String field) {
        BigDecimal r = v.setScale(scale, ROUNDING);
        if (r.precision() - r.scale() > precision - scale) {
            throw new ErrsException.Validation(field
                    + " too large: max " + (precision - scale)
                    + " integer digits and " + scale
                    + " decimal places");
        }
        return r;
    }

    /** Parse a legacy/DB decimal string or number; rejects null/blank. */
    public static BigDecimal parse(String v) {
        if (v == null || v.isBlank()) {
            throw new ErrsException.Validation("missing monetary value");
        }
        try {
            return new BigDecimal(v.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation("invalid monetary value: " + v);
        }
    }

    /** Null-safe getOrDefault ZERO. */
    public static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** True when |a-b| <= half a cent (cent-equality for reconciliation). */
    public static boolean eq(BigDecimal a, BigDecimal b) {
        return round2(nz(a)).compareTo(round2(nz(b))) == 0;
    }
}

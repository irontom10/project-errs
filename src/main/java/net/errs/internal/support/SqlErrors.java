package net.errs.internal.support;

import java.sql.SQLException;

/** Unique-key violation detection across the two supported stores:
 *  MariaDB reports vendor error 1062 (SQLState 23000); the H2
 *  portable/experiment store reports 23505 (SQLState 23505) with a
 *  different message. Module duplicate guards must accept both or
 *  experiment mode turns 409s into 500s. */
public final class SqlErrors {
    private SqlErrors() {}

    /** True when the cause chain carries a unique-key violation. */
    public static boolean isDuplicate(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof SQLException e
                    && (e.getErrorCode() == 1062 || e.getErrorCode() == 23505
                        || "23505".equals(e.getSQLState()))) {
                return true;
            }
            if (c.getCause() == c) {
                break; // defensive: self-caused exception
            }
        }
        return false;
    }
}

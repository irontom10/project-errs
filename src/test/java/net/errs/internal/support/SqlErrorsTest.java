package net.errs.internal.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** Unique-violation detection must accept both store dialects:
 *  MariaDB 1062/"23000" "Duplicate entry ..." and H2 23505/"23505"
 *  "Unique index or primary key violation". */
class SqlErrorsTest {

    @Test
    void mariaDbDuplicateKeyIsDuplicate() {
        assertTrue(SqlErrors.isDuplicate(new SQLException(
                "Duplicate entry 'X' for key 'uq'", "23000", 1062)));
    }

    @Test
    void h2UniqueViolationIsDuplicate() {
        assertTrue(SqlErrors.isDuplicate(new SQLException(
                "Unique index or primary key violation", "23505", 23505)));
    }

    @Test
    void wrappedCausesAreFound() {
        assertTrue(SqlErrors.isDuplicate(new RuntimeException("db",
                new IllegalStateException("write",
                        new SQLException("dup", "23000", 1062)))));
        assertTrue(SqlErrors.isDuplicate(new RuntimeException("db",
                new SQLException("dup", "23505", 23505))));
    }

    @Test
    void otherErrorsAreNotDuplicates() {
        assertFalse(SqlErrors.isDuplicate(
                new SQLException("FK fails", "23506", 1452)));
        assertFalse(SqlErrors.isDuplicate(new RuntimeException("x")));
        assertFalse(SqlErrors.isDuplicate(null));
    }
}

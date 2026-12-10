package net.errs.engine;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Transaction scope for the engine. Every public engine operation runs
 * inside exactly one {@code inTx} scope: a single JDBC connection with
 * autoCommit=false, committed on normal return, rolled back on ANY
 * RuntimeException (including ErrsException.Invariant). Nested scopes join
 * the outermost transaction (thread-local), so a composite operation
 * (e.g. complete WO = GL + invoice + AR) is atomic.
 *
 * <p>The engine owns transactions, not the caller and not Spring: it is
 * usable from any frontend (CLI, web, batch) with nothing but a DataSource.
 */
public final class EngineDb {

    /** Work unit executed inside an open transaction. */
    @FunctionalInterface
    public interface TxWork<T> {
        T run(Connection conn) throws SQLException;
    }

    private static final class TxHolder {
        static final ThreadLocal<Connection> CURRENT = new ThreadLocal<>();
    }

    private final DataSource dataSource;

    public EngineDb(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public DataSource dataSource() {
        return dataSource;
    }

    /** True when inside an active engine transaction (this thread). */
    public static boolean inTransaction() {
        return TxHolder.CURRENT.get() != null;
    }

    /**
     * Run work in one atomic transaction. If called within an existing
     * scope, joins it (no new connection, no independent commit).
     */
    public <T> T inTx(TxWork<T> work) {
        Connection outer = TxHolder.CURRENT.get();
        if (outer != null) {
            try {
                return work.run(outer);
            } catch (SQLException e) {
                throw sql(e);
            }
        }
        Connection conn = null;
        try {
            conn = dataSource.getConnection();
            conn.setAutoCommit(false);
            TxHolder.CURRENT.set(conn);
            T result = work.run(conn);
            conn.commit();
            return result;
        } catch (SQLException e) {
            rollbackQuietly(conn);
            throw sql(e);
        } catch (RuntimeException e) {
            rollbackQuietly(conn);
            throw e;
        } finally {
            TxHolder.CURRENT.remove();
            closeQuietly(conn);
        }
    }

    private static void rollbackQuietly(Connection conn) {
        if (conn == null) return;
        try {
            conn.rollback();
        } catch (SQLException ignored) {
            // connection is being discarded anyway
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) return;
        try {
            conn.setAutoCommit(true);
            conn.close();
        } catch (SQLException ignored) {
        }
    }

    private static ErrsException sql(SQLException e) {
        // Business errors are typed before they reach here; a SQLException
        // escaping to this layer means constraint/infra failure — surface as
        // Invariant so callers always roll back.
        return new ErrsException.Invariant("database failure: " + e.getMessage(), e);
    }

    // ---- small JDBC helpers (used by engine services) ----

    /** Query returning column value of the single row, or null when no row. */
    public static <T> T querySingle(Connection conn, String sql,
                                    RowMapper<T> mapper, Object... args)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapper.map(rs) : null;
            }
        }
    }

    public static <T> List<T> queryList(Connection conn, String sql,
                                        RowMapper<T> mapper, Object... args)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                List<T> out = new ArrayList<>();
                while (rs.next()) out.add(mapper.map(rs));
                return out;
            }
        }
    }

    /** Ordered map of column->value for the single row, or null. */
    public static Map<String, Object> queryRow(Connection conn, String sql,
                                               Object... args) throws SQLException {
        return querySingle(conn, sql, rs -> {
            ResultSetMetaDataNames names = new ResultSetMetaDataNames(rs);
            Map<String, Object> m = new LinkedHashMap<>();
            for (String n : names.columns()) m.put(n, rs.getObject(n));
            return m;
        }, args);
    }

    public static void exec(Connection conn, String sql, Object... args)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, args);
            ps.executeUpdate();
        }
    }

    /** INSERT returning the AUTO_INCREMENT key. */
    public static long insertReturnKey(Connection conn, String sql,
                                       Object... args) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql,
                Statement.RETURN_GENERATED_KEYS)) {
            bind(ps, args);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
                throw new ErrsException.Invariant("insert produced no key: " + sql);
            }
        }
    }

    @FunctionalInterface
    public interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    private static void bind(PreparedStatement ps, Object... args)
            throws SQLException {
        for (int i = 0; i < args.length; i++) {
            ps.setObject(i + 1, args[i]);
        }
    }

    /** Minimal column-name holder. */
    private record ResultSetMetaDataNames(ResultSet rs) {
        List<String> columns() {
            try {
                var md = rs.getMetaData();
                List<String> out = new ArrayList<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    out.add(md.getColumnLabel(i));
                }
                return out;
            } catch (SQLException e) {
                throw new ErrsException.Invariant("metadata failure", e);
        }
        }
    }

}

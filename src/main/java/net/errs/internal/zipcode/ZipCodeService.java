package net.errs.internal.zipcode;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Zip-code lookup (legacy tblZipCodes: Zip/City/State/StateName, used by
 * frmZipCodes / frmZipCodesSub under System -> System Utilities -> Edit
 * Drop Down Lists to autofill city/state on address entry).
 *
 * <p>Shop-scoped convenience data; migration 005 creates {@code zip_codes}
 * and tools/import_zipcodes.py lands the HIST rows with
 * external_record_links traceability (entity_type 'zip_code'). Deletes are
 * hard (convenience reference data; the external link row is removed in the
 * same transaction so no dangling trace remains).
 */
@Service
public class ZipCodeService {

    public record ZipRow(long id, String zip, String city, String state,
                         String stateName) {}

    private final javax.sql.DataSource dataSource;
    private final long shopId;
    private final EngineDb db;

    public ZipCodeService(javax.sql.DataSource dataSource, ShopContext shop) {
        this.dataSource = dataSource;
        this.shopId = shop.shopId();
        this.db = new EngineDb(dataSource);
    }

    /** All shop zip codes ordered by zip; optional LIKE filter on zip/city. */
    public List<ZipRow> list(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT zip_code_id, zip_code, city, state, state_name"
                + " FROM zip_codes WHERE shop_id = ?"
                + " AND (zip_code LIKE ? OR city LIKE ? OR state LIKE ?)"
                + " ORDER BY zip_code",
                rs -> new ZipRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getString(5)),
                shopId, like, like, like));
    }

    /** Shared list grid columns for the zip-code list. Business
     *  identifiers only (no DB PK columns); the zip primary key stays
     *  a routing value and the unique ORDER BY tie breaker. */
    public static List<ListGrid.Column> gridColumns() {
        return List.of(
                new ListGrid.Column("zip", "Zip", "text", "z.zip_code"),
                new ListGrid.Column("city", "City", "text", "z.city"),
                new ListGrid.Column("state", "State", "text", "z.state"),
                new ListGrid.Column("stateName", "State Name", "text",
                        "z.state_name"));
    }

    private static Map<String, Object> mapZipRow(
            java.sql.ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("zip", rs.getString(2));
        m.put("city", rs.getString(3));
        m.put("state", rs.getString(4));
        m.put("stateName", rs.getString(5));
        return m;
    }

    /** One page of shop zip codes for the grid. The legacy q search
     *  (zip/city/state fragment) feeds ONE predicate shared by the
     *  count and the row query; sorting applies before LIMIT with the
     *  zip primary key as the unique tie breaker; the default sort
     *  preserves the legacy zip_code ordering. Shop-scoped. */
    public ListGrid.Page<Map<String, Object>> gridPage(
            String q, int page, int size, Map<String, String> form) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = gridColumns();
        var sort = ListGrid.sort(form, columns, "zip");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "z.zip_code_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE z.shop_id = ?"
                + " AND (z.zip_code LIKE ? ESCAPE '!'"
                + " OR z.city LIKE ? ESCAPE '!'"
                + " OR z.state LIKE ? ESCAPE '!')"
                + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(like);
        args.add(like);
        args.add(like);
        args.addAll(filters.args());
        String base = " FROM zip_codes z" + predicate;
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT z.zip_code_id, z.zip_code, z.city, z.state,"
                    + " z.state_name" + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    ZipCodeService::mapZipRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Legacy autofill lookup: exact zip -> city/state (404 if unknown). */
    public ZipRow lookup(String zip) {
        String z = zip == null ? "" : zip.trim();
        if (z.isEmpty()) {
            throw new ErrsException.Validation("zip code required");
        }
        ZipRow row = db.inTx(conn -> EngineDb.querySingle(conn,
                "SELECT zip_code_id, zip_code, city, state, state_name"
                + " FROM zip_codes WHERE shop_id = ? AND zip_code = ?",
                rs -> new ZipRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getString(5)),
                shopId, z));
        if (row == null) {
            throw new ErrsException.NotFound("zip code not found: " + z);
        }
        return row;
    }

    public long create(String zip, String city, String state,
                       String stateName) {
        String z = zip == null ? "" : zip.trim();
        if (z.isEmpty()) {
            throw new ErrsException.Validation("zip code required");
        }
        // QA-3: column-width caps keep overlong input a 400 at the
        // edge instead of a strict-mode truncation 500; widths match
        // portable-v1.sql and MySQL.
        if (z.length() > 20) {
            throw new ErrsException.Validation(
                    "zip code too long (max 20 characters)");
        }
        String c = cap(city, 64, "city");
        String st = cap(state, 8, "state");
        String sn = cap(stateName, 64, "state name");
        try {
            return db.inTx(conn -> EngineDb.insertReturnKey(conn,
                    "INSERT INTO zip_codes (shop_id, zip_code, city, state,"
                    + " state_name) VALUES (?, ?, ?, ?, ?)",
                    shopId, z, c, st, sn));
        } catch (ErrsException e) {
            // EngineDb wraps SQL errors as Invariant("database failure: ...")
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                throw new ErrsException.Duplicate(
                        "zip code already exists: " + z);
            }
            throw e;
        } catch (RuntimeException e) {
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                throw new ErrsException.Duplicate(
                        "zip code already exists: " + z);
            }
            throw e;
        }
    }

    public void update(long id, String city, String state, String stateName) {
        String c = cap(city, 64, "city");
        String st = cap(state, 8, "state");
        String sn = cap(stateName, 64, "state name");
        db.inTx(conn -> {
            requireExists(conn, id);
            EngineDb.exec(conn,
                    "UPDATE zip_codes SET city = ?, state = ?, state_name = ?"
                    + " WHERE shop_id = ? AND zip_code_id = ?",
                    c, st, sn, shopId, id);
            return id;
        });
    }

    /** Hard delete + remove the external link row (same transaction).
     *  Single-table delete with a bound entity type: the old
     *  multi-table "DELETE rl FROM ... JOIN" form is MySQL-only
     *  syntax (the experiment-mode H2 store rejects it), and the join
     *  was redundant — requireExists already proved the row exists
     *  and local_id is bound. */
    public void delete(long id) {
        db.inTx(conn -> {
            requireExists(conn, id);
            EngineDb.exec(conn,
                    "DELETE FROM zip_codes WHERE shop_id = ? AND zip_code_id = ?",
                    shopId, id);
            EngineDb.exec(conn,
                    "DELETE FROM external_record_links"
                    + " WHERE entity_type = 'zip_code' AND local_id = ?",
                    id);
            return id;
        });
    }

    private void requireExists(Connection conn, long id) throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM zip_codes WHERE shop_id = ?"
                + " AND zip_code_id = ?",
                rs -> rs.getLong(1), shopId, id);
        if (n == null || n == 0) {
            throw new ErrsException.NotFound("zip code not found: " + id);
        }
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** Text within the column width; overlong input is a 400 at the
     *  edge instead of a strict-mode truncation 500 (QA-3). Widths
     *  match portable-v1.sql and MySQL. */
    private static String cap(String s, int max, String field) {
        String t = trim(s);
        if (t.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return t;
    }
}
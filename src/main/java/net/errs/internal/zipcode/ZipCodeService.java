package net.errs.internal.zipcode;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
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
        try {
            return db.inTx(conn -> EngineDb.insertReturnKey(conn,
                    "INSERT INTO zip_codes (shop_id, zip_code, city, state,"
                    + " state_name) VALUES (?, ?, ?, ?, ?)",
                    shopId, z, trim(city), trim(state), trim(stateName)));
        } catch (ErrsException e) {
            // EngineDb wraps SQL errors as Invariant("database failure: ...")
            if (isDuplicate(e)) {
                throw new ErrsException.Validation(
                        "zip code already exists: " + z);
            }
            throw e;
        } catch (RuntimeException e) {
            if (isDuplicate(e)) {
                throw new ErrsException.Validation(
                        "zip code already exists: " + z);
            }
            throw e;
        }
    }

    public void update(long id, String city, String state, String stateName) {
        db.inTx(conn -> {
            requireExists(conn, id);
            EngineDb.exec(conn,
                    "UPDATE zip_codes SET city = ?, state = ?, state_name = ?"
                    + " WHERE shop_id = ? AND zip_code_id = ?",
                    trim(city), trim(state), trim(stateName), shopId, id);
            return id;
        });
    }

    /** Hard delete + remove the external link row (same transaction). */
    public void delete(long id) {
        db.inTx(conn -> {
            requireExists(conn, id);
            EngineDb.exec(conn,
                    "DELETE FROM zip_codes WHERE shop_id = ? AND zip_code_id = ?",
                    shopId, id);
            EngineDb.exec(conn,
                    "DELETE rl FROM external_record_links rl"
                    + " JOIN zip_codes z ON z.zip_code_id = rl.local_id"
                    + " WHERE rl.entity_type = 'zip_code'"
                    + " AND rl.local_id = ?", id);
            return id;
        });
    }

    private void requireExists(Connection conn, long id) throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM zip_codes WHERE shop_id = ?"
                + " AND zip_code_id = ?",
                rs -> rs.getLong(1), shopId, id);
        if (n == null || n == 0) {
            throw new ErrsException.Validation("zip code not found: " + id);
        }
    }

    private static boolean isDuplicate(RuntimeException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String m = t.getMessage();
            if (m != null && m.contains("Duplicate entry")) {
                return true;
            }
        }
        return false;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
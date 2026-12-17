package net.errs.internal.workorder;

import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Standard recommendations library — legacy tblStandardRecommendations
 * (kb/03-db-schema-raw.sql:1009: RecID / RecTitle Text(50) / RecDetail
 * Memo(255)) behind frmStrdRec ("Standard Recommendations" datasheet,
 * corpus 29451-29520: txtRecTitle/txtRecDetail over SELECT DISTINCTROW
 * RecID, RecTitle, RecDetail FROM tblStandardRecommendations). The
 * library is 0 rows in the shop MDB but is a maintained surface for
 * the WO detail recommendations field; migration 0019 creates the ERRS
 * counterpart empty. Shop-scoped like the reminders family.
 */
@Service
public class StandardRecommendationsService {

    /** One library entry (legacy RecID/RecTitle/RecDetail). */
    public record RecRow(long id, String title, String detail) {}

    private final DataSource dataSource;
    private final long shopId;
    private final EngineDb db;

    public StandardRecommendationsService(DataSource dataSource,
                                          ShopContext shop) {
        this.dataSource = dataSource;
        this.shopId = shop.shopId();
        this.db = new EngineDb(dataSource);
    }

    /** Full library, or the title/detail LIKE subset when q is set
     *  (legacy frmStrdRecQL convenience query intent — the shared
     *  lstPRTypes quick-list component has no form definition in the
     *  corpus; the search box is the honest equivalent). */
    public List<RecRow> list(String q) {
        String needle = q == null ? "" : q.trim();
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT recommendation_id, rec_title, rec_detail"
                + " FROM standard_recommendations"
                + " WHERE shop_id = ?"
                + " AND (? = '' OR rec_title LIKE ? OR rec_detail LIKE ?)"
                + " ORDER BY rec_title, recommendation_id",
                rs -> new RecRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)),
                shopId, needle,
                "%" + needle.replace("%", "\\%").replace("_", "\\_") + "%",
                "%" + needle.replace("%", "\\%").replace("_", "\\_") + "%"));
    }

    public RecRow get(long id) {
        return db.inTx(conn -> {
            RecRow row = EngineDb.querySingle(conn,
                    "SELECT recommendation_id, rec_title, rec_detail"
                    + " FROM standard_recommendations"
                    + " WHERE shop_id = ? AND recommendation_id = ?",
                    rs -> new RecRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3)),
                    shopId, id);
            if (row == null) {
                throw new ErrsException.NotFound(
                        "standard recommendation not found: " + id);
            }
            return row;
        });
    }

    public long create(Map<String, String> f) {
        String title = require(f, "title", 50);
        String detail = require(f, "detail", 255);
        return db.inTx(conn -> {
            EngineDb.exec(conn,
                    "INSERT INTO standard_recommendations"
                    + " (shop_id, rec_title, rec_detail)"
                    + " VALUES (?, ?, ?)",
                    shopId, title, detail);
            Long id = EngineDb.querySingle(conn, "SELECT LAST_INSERT_ID();",
                    rs -> rs.getLong(1));
            return id == null ? 0L : id;
        });
    }

    public void update(long id, Map<String, String> f) {
        String title = require(f, "title", 50);
        String detail = require(f, "detail", 255);
        db.inTx(conn -> {
            get(conn, id);
            EngineDb.exec(conn,
                    "UPDATE standard_recommendations"
                    + " SET rec_title = ?, rec_detail = ?"
                    + " WHERE shop_id = ? AND recommendation_id = ?",
                    title, detail, shopId, id);
            return null;
        });
    }

    public void delete(long id) {
        db.inTx(conn -> {
            get(conn, id);
            EngineDb.exec(conn,
                    "DELETE FROM standard_recommendations"
                    + " WHERE shop_id = ? AND recommendation_id = ?",
                    shopId, id);
            return null;
        });
    }

    private RecRow get(java.sql.Connection conn, long id)
            throws java.sql.SQLException {
        RecRow row = EngineDb.querySingle(conn,
                "SELECT recommendation_id, rec_title, rec_detail"
                + " FROM standard_recommendations"
                + " WHERE shop_id = ? AND recommendation_id = ?",
                rs -> new RecRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)),
                shopId, id);
        if (row == null) {
            throw new ErrsException.NotFound(
                    "standard recommendation not found: " + id);
        }
        return row;
    }

    /** Legacy RecTitle Text(50) / RecDetail Memo(255): a missing or
     *  overlong field is a caller error (400), never a raw truncation. */
    private static String require(Map<String, String> f, String field,
            int max) {
        String v = f.get(field);
        v = v == null ? null : v.trim();
        if (v == null || v.isEmpty()) {
            throw new ErrsException.Validation(
                    "recommendation " + field + " required");
        }
        if (v.length() > max) {
            throw new ErrsException.Validation(
                    "recommendation " + field + " too long (max "
                    + max + " characters)");
        }
        return v;
    }
}

package net.errs.internal.vehicle;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.EngineDb.RowMapper;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Vehicle dropdown catalogs (legacy tblMakes / tblModels / tblEngines /
 * tblVehicleTrans, maintained under System -> System Utilities -> Edit
 * Drop Down Lists: frmMakeList, frmVehicleAddModelToList, frmVehicleEngSub,
 * frmVehicleTransSub). Migration 007; tools/import_vehicle_catalog.py
 * lands the HIST rows (case-insensitive dedup — legacy allowed case
 * variants the ci-collation unique keys reject).
 *
 * <p>Reference data only: legacy asset make/model/engine/transmission
 * values are free text and often do not match the catalogs (verified
 * against errs_db_2 assets), so vehicle entry stays free-text (kb/13
 * delta). Deletes are hard + remove the external link row (same tx).
 */
@Service
public class VehicleCatalogService {

    public record MakeRow(long id, String name) {}

    public record ModelRow(long id, String makeName, String name) {}

    public record EngineRow(long id, String description) {}

    public record TransRow(long id, String code, String description) {}

    private final javax.sql.DataSource dataSource;
    private final long shopId;
    private final EngineDb db;

    public VehicleCatalogService(javax.sql.DataSource dataSource,
                                 ShopContext shop) {
        this.dataSource = dataSource;
        this.shopId = shop.shopId();
        this.db = new EngineDb(dataSource);
    }

    public List<MakeRow> makes() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT make_id, name FROM vehicle_makes WHERE shop_id = ?"
                + " ORDER BY name",
                rs -> new MakeRow(rs.getLong(1), rs.getString(2)),
                shopId));
    }

    public List<ModelRow> models() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT m.model_id, COALESCE(k.name, ''), m.name"
                + " FROM vehicle_models m LEFT JOIN vehicle_makes k"
                + " ON k.make_id = m.make_id"
                + " WHERE m.shop_id = ? ORDER BY k.name, m.name",
                rs -> new ModelRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)),
                shopId));
    }

    public List<EngineRow> engines() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT engine_id, description FROM vehicle_engines"
                + " WHERE shop_id = ? ORDER BY description",
                rs -> new EngineRow(rs.getLong(1), rs.getString(2)),
                shopId));
    }

    public List<TransRow> transmissions() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT trans_id, trans_code, description"
                + " FROM vehicle_transmissions WHERE shop_id = ?"
                + " ORDER BY description",
                rs -> new TransRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3)),
                shopId));
    }

    // ---- shared list grid (lists-r3 integrator pass) ----
    //
    // Four parallel reference lists under one tabbed page. Each tab's
    // list is a grid page of its own: business identifiers only (no DB
    // PK columns), ONE shared predicate for COUNT and rows, sort before
    // LIMIT with the tab's PK as the unique tie breaker, shop scope.
    // The unpaginated reads above stay for the API and for the
    // add-model make dropdown.

    public static List<ListGrid.Column> makeColumns() {
        return List.of(
                new ListGrid.Column("make", "Make", "text", "k.name"));
    }

    public static List<ListGrid.Column> modelColumns() {
        return List.of(
                new ListGrid.Column("make", "Make", "text",
                        "COALESCE(k.name, '')"),
                new ListGrid.Column("model", "Model", "text", "m.name"));
    }

    public static List<ListGrid.Column> engineColumns() {
        return List.of(
                new ListGrid.Column("engine", "Engine", "text",
                        "e.description"));
    }

    public static List<ListGrid.Column> transmissionColumns() {
        return List.of(
                new ListGrid.Column("code", "Code", "text", "t.trans_code"),
                new ListGrid.Column("description", "Description", "text",
                        "t.description"));
    }

    /** One page of a catalog tab. {@code base} carries the FROM clause
     *  and the shop-scoped predicate; {@code qSql} the shared legacy
     *  q search (one LIKE placeholder per {@code qArgs}); {@code tie}
     *  the unique PK tie breaker; {@code fallback} the legacy default
     *  sort column. */
    private ListGrid.Page<Map<String, Object>> gridPage(
            List<ListGrid.Column> columns, String fallback, String tie,
            String base, String qSql, int qArgs,
            String select, RowMapper<Map<String, Object>> mapper,
            String q, int page, int size, Map<String, String> form) {
        int limit = ListGrid.size(size);
        var sort = ListGrid.sort(form, columns, fallback);
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, tie);
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        // base carries FROM + the shop-scoped predicate (its own
        // WHERE and placeholder), so no extra WHERE is injected here.
        String predicate = " " + base + qSql + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        for (int i = 0; i < qArgs; i++) {
            args.add(like);
        }
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    select + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    mapper, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public ListGrid.Page<Map<String, Object>> makeGridPage(
            String q, int page, int size, Map<String, String> form) {
        return gridPage(makeColumns(), "make", "k.make_id",
                "FROM vehicle_makes k WHERE k.shop_id = ?",
                " AND (k.name LIKE ? ESCAPE '!')", 1,
                "SELECT k.make_id, k.name", rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("make", rs.getString(2));
                    return m;
                },
                q, page, size, form);
    }

    public ListGrid.Page<Map<String, Object>> modelGridPage(
            String q, int page, int size, Map<String, String> form) {
        return gridPage(modelColumns(), "make", "m.model_id",
                "FROM vehicle_models m LEFT JOIN vehicle_makes k"
                + " ON k.make_id = m.make_id WHERE m.shop_id = ?",
                " AND (COALESCE(k.name, '') LIKE ? ESCAPE '!'"
                + " OR m.name LIKE ? ESCAPE '!')", 2,
                "SELECT m.model_id, COALESCE(k.name, ''), m.name", rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("makeName", rs.getString(2));
                    m.put("model", rs.getString(3));
                    return m;
                },
                q, page, size, form);
    }

    public ListGrid.Page<Map<String, Object>> engineGridPage(
            String q, int page, int size, Map<String, String> form) {
        return gridPage(engineColumns(), "engine", "e.engine_id",
                "FROM vehicle_engines e WHERE e.shop_id = ?",
                " AND (e.description LIKE ? ESCAPE '!')", 1,
                "SELECT e.engine_id, e.description", rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("engine", rs.getString(2));
                    return m;
                },
                q, page, size, form);
    }

    public ListGrid.Page<Map<String, Object>> transmissionGridPage(
            String q, int page, int size, Map<String, String> form) {
        return gridPage(transmissionColumns(), "description", "t.trans_id",
                "FROM vehicle_transmissions t WHERE t.shop_id = ?",
                " AND (t.trans_code LIKE ? ESCAPE '!'"
                + " OR t.description LIKE ? ESCAPE '!')", 2,
                "SELECT t.trans_id, t.trans_code, t.description", rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("description", rs.getString(3));
                    return m;
                },
                q, page, size, form);
    }

    public long addMake(String name) {
        String n = require(name, 255, "make name");
        return insert("vehicle_makes", "INSERT INTO vehicle_makes"
                + " (shop_id, name) VALUES (?, ?)", shopId, n);
    }

    public long addModel(Long makeId, String name) {
        String n = require(name, 255, "model name");
        return insert("vehicle_models",
                "INSERT INTO vehicle_models (shop_id, make_id, name)"
                + " VALUES (?, ?, ?)", shopId, makeId, n);
    }

    public long addEngine(String description) {
        String d = require(description, 50, "engine description");
        return insert("vehicle_engines",
                "INSERT INTO vehicle_engines (shop_id, description)"
                + " VALUES (?, ?)", shopId, d);
    }

    public long addTransmission(String code, String description) {
        String c = require(code, 64, "transmission code");
        return insert("vehicle_transmissions",
                "INSERT INTO vehicle_transmissions (shop_id, trans_code,"
                + " description) VALUES (?, ?, ?)",
                shopId, c,
                optional(description, 50, "transmission description"));
    }

    public void deleteMake(long id) {
        delete("vehicle_makes", "make_id", id);
    }

    public void deleteModel(long id) {
        delete("vehicle_models", "model_id", id);
    }

    public void deleteEngine(long id) {
        delete("vehicle_engines", "engine_id", id);
    }

    public void deleteTransmission(long id) {
        delete("vehicle_transmissions", "trans_id", id);
    }

    private long insert(String entity, String sql, Object... args) {
        try {
            return db.inTx(conn -> EngineDb.insertReturnKey(conn, sql,
                    args));
        } catch (ErrsException e) {
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                throw new ErrsException.Duplicate(
                        "duplicate catalog entry");
            }
            throw e;
        } catch (RuntimeException e) {
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                throw new ErrsException.Duplicate(
                        "duplicate catalog entry");
            }
            throw e;
        }
    }

    private void delete(String table, String pk, long id) {
        db.inTx(conn -> {
            requireExists(conn, table, pk, id);
            EngineDb.exec(conn, "DELETE FROM " + table
                    + " WHERE shop_id = ? AND " + pk + " = ?",
                    shopId, id);
            // Single-table delete (the MySQL-only multi-table JOIN
            // form fails on the experiment-mode H2 store; the join
            // was redundant — requireExists proved the row exists).
            EngineDb.exec(conn,
                    "DELETE FROM external_record_links"
                    + " WHERE entity_type = ? AND local_id = ?",
                    entityType(table), id);
            return id;
        });
    }

    private static String entityType(String table) {
        switch (table) {
            case "vehicle_makes": return "vehicle_make";
            case "vehicle_models": return "vehicle_model";
            case "vehicle_engines": return "vehicle_engine";
            default: return "vehicle_transmission";
        }
    }

    private void requireExists(Connection conn, String table, String pk,
                               long id) throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM " + table
                + " WHERE shop_id = ? AND " + pk + " = ?",
                rs -> rs.getLong(1), shopId, id);
        if (n == null || n == 0) {
            throw new ErrsException.NotFound(
                    "catalog entry not found: " + id);
        }
    }

    /** Required text within the column width. The cap keeps
     *  overlong input a 400-class Validation at the edge instead of
     *  a strict-mode database truncation surfacing as 500 (QA-3 —
     *  engine description is varchar(50), so realistic descriptions
     *  overflowed). Max mirrors the target column; portable-v1.sql
     *  and MySQL agree on every width. */
    private static String require(String s, int max, String field) {
        String t = trim(s);
        if (t.isEmpty()) {
            throw new ErrsException.Validation(field + " required");
        }
        if (t.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return t;
    }

    /** Optional text within the column width (same QA-3 cap). */
    private static String optional(String s, int max, String field) {
        String t = trim(s);
        if (t.length() > max) {
            throw new ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return t;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
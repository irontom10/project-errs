package net.errs.internal.labor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.internal.parts.PartService;
import net.errs.engine.Money;
import org.springframework.stereotype.Service;

/**
 * Labor master data: labor codes (legacy tblLaborTypes) and the
 * per-price-level hourly rates (labor_prices). Legacy bills labor as
 * LaborTotal = round_half_up(LaborRate x EstTime, 2) (kb/08 §2.2); the
 * engine performs that math at posting time — this module only stores
 * master data and displays rates, never recomputes billed money.
 *
 * <p>Employee rate overview is read-only: the schema has no per-employee
 * rate table (rates are snapshots on work_order_labor), so the overview
 * reports snapshot statistics without mutating anything.
 */
@Service
public class LaborService {

    /** One page of a list query. */
    public record Page<T>(List<T> items, long total, int page, int size) {
        public int pages() {
            return size <= 0 ? 0 : (int) ((total + size - 1) / size);
        }
    }

    public record CodeRow(long laborCodeId, String code, String title,
                          String description, BigDecimal defaultHours,
                          boolean taxable, boolean active,
                          String trackId, String trackDescription) {}

    /** Labor track type option (legacy tblLaborTrackTypes, cboLaborTrackTypes). */
    public record TrackRow(String trackId, String description) {}

    /** Track types for the list filter select (shop-scoped). */
    public java.util.List<TrackRow> tracks() {
        return db.inTx(conn -> net.errs.engine.EngineDb.queryList(conn,
                "SELECT track_id, description FROM labor_track_types"
                + " WHERE shop_id = ? ORDER BY description, track_id",
                rs -> new TrackRow(rs.getString(1), rs.getString(2)),
                shopId));
    }

    /**
     * Add a labor track type (legacy frmAddLaborTrackType "Add Labor
     * Track Type": TrackID + Description, buttons Save and Exit /
     * Cancel). Shop-scoped (PK shop_id+track_id); account/labor_rate
     * take schema defaults. Duplicate track id -> 409.
     */
    public void addTrack(String trackId, String description) {
        String id = trackId == null ? "" : trackId.trim();
        String desc = description == null ? "" : description.trim();
        if (id.isEmpty()) {
            throw new net.errs.engine.ErrsException.Validation(
                    "track id required");
        }
        if (desc.isEmpty()) {
            throw new net.errs.engine.ErrsException.Validation(
                    "track description required");
        }
        // QA F4 width contract: labor_track_types.track_id and
        // description are VARCHAR(50).
        cap(id, 50, "track id");
        cap(desc, 50, "track description");
        db.inTx(conn -> {
            Long n = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM labor_track_types"
                    + " WHERE shop_id = ? AND track_id = ?",
                    rs -> rs.getLong(1), shopId, id);
            if (n != null && n > 0) {
                throw new net.errs.engine.ErrsException.Duplicate(
                        "labor track type already exists: " + id);
            }
            net.errs.engine.EngineDb.exec(conn,
                    "INSERT INTO labor_track_types (track_id, shop_id,"
                    + " description) VALUES (?, ?, ?)", id, shopId, desc);
            return null;
        });
    }

    /** Grid columns for the Labor Track Types list. */
    public static List<ListGrid.Column> trackColumns() {
        return List.of(
                new ListGrid.Column("trackId", "Track ID", "text",
                        "t.track_id"),
                new ListGrid.Column("description", "Description", "text",
                        "t.description"));
    }

    /** Paged track list: COUNT and rows share ONE predicate, sorting
     *  applies before LIMIT, track_id is the unique tie breaker. */
    public ListGrid.Page<TrackRow> trackPage(int page, int size,
                                             Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = trackColumns();
        var sort = ListGrid.sort(form, columns, "description");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "t.track_id");
        String predicate = " WHERE t.shop_id = ?" + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM labor_track_types t" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<TrackRow> rows = net.errs.engine.EngineDb.queryList(conn,
                    "SELECT t.track_id, t.description FROM labor_track_types t"
                    + predicate + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new TrackRow(rs.getString(1), rs.getString(2)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public record PriceRow(long laborCodeId, String code, String title,
                           long priceLevelId, String levelCode,
                           BigDecimal hourlyRate) {}

    public record EmployeeRow(long employeeId, String employeeCode,
                              String firstName, String lastName,
                              boolean active, long laborLines,
                              BigDecimal minRate, BigDecimal avgRate,
                              BigDecimal maxRate) {}

    private final javax.sql.DataSource dataSource;
    private final long shopId;
    private final net.errs.engine.EngineDb db;

    public LaborService(javax.sql.DataSource dataSource, ShopContext shop) {
        this.dataSource = dataSource;
        this.shopId = shop.shopId();
        this.db = new net.errs.engine.EngineDb(dataSource);
    }

    // ---- labor codes ----

    public Page<CodeRow> codes(String q, String title, String track,
                           int page, int size) {
        String ttl = title == null ? "" : title.trim();
        String query = q == null ? "" : q.trim();
        String trk = track == null ? "" : track.trim();
        int p = Math.max(1, page);
        int s = Math.min(500, Math.max(1, size));
        return db.inTx(conn -> {
            Long total = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM labor_codes lc WHERE ("
                    + " ? = '' OR lc.code = ?"
                    + " OR lc.code LIKE CONCAT(?, '%')"
                    + " OR lc.title LIKE CONCAT('%', ?, '%'))"
                    + " AND (? = '' OR lc.title LIKE CONCAT('%', ?,"
                    + " '%'))"
                    + " AND (? = '' OR lc.track_id = ?)",
                    rs -> rs.getLong(1), query, query, query, query,
                    ttl, ttl, trk, trk);
            return new Page<>(net.errs.engine.EngineDb.queryList(conn,
                    "SELECT lc.labor_code_id, lc.code, lc.title,"
                    + " lc.description, lc.default_hours, lc.taxable,"
                    + " lc.active, lc.track_id, t.description"
                    + " FROM labor_codes lc"
                    + " LEFT JOIN labor_track_types t"
                    + " ON t.track_id = lc.track_id AND t.shop_id = ?"
                    + " WHERE ("
                    + " ? = '' OR lc.code = ?"
                    + " OR lc.code LIKE CONCAT(?, '%')"
                    + " OR lc.title LIKE CONCAT('%', ?, '%'))"
                    + " AND (? = '' OR lc.title LIKE CONCAT('%', ?,"
                    + " '%'))"
                    + " AND (? = '' OR lc.track_id = ?)"
                    + " ORDER BY lc.code LIMIT ? OFFSET ?",
                    rs -> new CodeRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getBigDecimal(5), rs.getBoolean(6),
                            rs.getBoolean(7), rs.getString(8),
                            rs.getString(9)),
                    shopId, query, query, query, query, ttl, ttl,
                    trk, trk, s, (p - 1) * s),
                    total == null ? 0 : total, p, s);
        });
    }

    /** Grid columns for the Labor Type Search list. The labor code id
     *  stays the row key / tie breaker, never a column. */
    public static List<ListGrid.Column> codeColumns() {
        return List.of(
                new ListGrid.Column("code", "Labor Type ID", "text",
                        "lc.code"),
                new ListGrid.Column("title", "Title", "text",
                        "lc.title"),
                new ListGrid.Column("description", "Description", "text",
                        "COALESCE(lc.description, '')"),
                new ListGrid.Column("track", "Track", "text",
                        "CASE WHEN t.description IS NOT NULL"
                        + " THEN CONCAT(t.description, ' [',"
                        + " lc.track_id, ']')"
                        + " ELSE COALESCE(lc.track_id, '') END"),
                new ListGrid.Column("defaultHours", "Default Hours",
                        "number", "lc.default_hours"),
                new ListGrid.Column("taxable", "Taxable", "text",
                        "CASE WHEN lc.taxable THEN 'Y' ELSE 'N' END"),
                new ListGrid.Column("active", "Active", "text",
                        "CASE WHEN lc.active THEN 'Y' ELSE 'N' END"));
    }

    /** Paged labor code list: COUNT and rows share ONE predicate
     *  (legacy code/title search + track scope), sorting applies before
     *  LIMIT and labor_code_id is the unique tie breaker. Null default
     *  hours stay null. */
    public ListGrid.Page<CodeRow> codePage(int page, int size,
                                           Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = codeColumns();
        var sort = ListGrid.sort(form, columns, "code");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "lc.labor_code_id");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String track = form.get("track") == null ? ""
                : form.get("track").trim();
        String predicate = " FROM labor_codes lc"
                + " LEFT JOIN labor_track_types t"
                + " ON t.track_id = lc.track_id AND t.shop_id = ?"
                + " WHERE (? = '' OR lc.code = ?"
                + " OR lc.code LIKE CONCAT(?, '%')"
                + " OR lc.title LIKE CONCAT('%', ?, '%'))"
                + " AND (? = '' OR lc.track_id = ?)"
                + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        java.util.Collections.addAll(args, query, query, query, query);
        args.add(track);
        args.add(track);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<CodeRow> rows = net.errs.engine.EngineDb.queryList(conn,
                    "SELECT lc.labor_code_id, lc.code, lc.title,"
                    + " lc.description, lc.default_hours, lc.taxable,"
                    + " lc.active, lc.track_id, t.description"
                    + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    rs -> new CodeRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getBigDecimal(5), rs.getBoolean(6),
                            rs.getBoolean(7), rs.getString(8),
                            rs.getString(9)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public CodeRow code(long id) {
        return db.inTx(conn -> net.errs.engine.EngineDb.querySingle(conn,
                "SELECT lc.labor_code_id, lc.code, lc.title, lc.description,"
                + " lc.default_hours, lc.taxable, lc.active, lc.track_id,"
                + " t.description FROM labor_codes lc"
                + " LEFT JOIN labor_track_types t"
                + " ON t.track_id = lc.track_id AND t.shop_id = ?"
                + " WHERE lc.labor_code_id = ?",
                rs -> new CodeRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getBoolean(6),
                        rs.getBoolean(7), rs.getString(8),
                        rs.getString(9)), shopId, id));
    }

    public record CodeRequest(String code, String title, String description,
                              BigDecimal defaultHours, Boolean taxable,
                              Boolean active, String trackId) {}

    /** Track id -> null when unset; a set id must exist for the shop. */
    private String trackOrNull(net.errs.engine.EngineDb db, String trackId) {
        String id = trackId == null ? "" : trackId.trim();
        if (id.isEmpty()) return null;
        Long exists = db.inTx(conn -> net.errs.engine.EngineDb.querySingle(
                conn, "SELECT COUNT(*) FROM labor_track_types"
                + " WHERE shop_id = ? AND track_id = ?",
                rs -> rs.getLong(1), shopId, id));
        if (exists == null || exists == 0) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown labor track type: " + id);
        }
        return id;
    }

    public long createCode(CodeRequest req) {
        validateCode(req);
        String track = trackOrNull(db, req.trackId());
        return db.inTx(conn -> {
            Long existing = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT labor_code_id FROM labor_codes WHERE code = ?",
                    rs -> rs.getLong(1), req.code().trim());
            if (existing != null) {
                throw new net.errs.engine.ErrsException.Duplicate(
                        "labor code already exists: " + req.code());
            }
            try {
                return net.errs.engine.EngineDb.insertReturnKey(conn,
                        "INSERT INTO labor_codes (code, title, description,"
                        + " default_hours, taxable, active, track_id)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                        req.code().trim(), req.title().trim(),
                        req.description(), hoursOrNull(req.defaultHours()),
                        req.taxable() != null && req.taxable(),
                        req.active() == null || req.active(), track);
            } catch (java.sql.SQLException e) {
                throw PartService.duplicateOrInvariant(
                        "labor code", req.code(), e);
            }
        });
    }

    public void updateCode(long id, CodeRequest req) {
        validateCode(req);
        String track = trackOrNull(db, req.trackId());
        db.inTx(conn -> {
            requireCode(conn, id);
            try {
                net.errs.engine.EngineDb.exec(conn,
                        "UPDATE labor_codes SET code = ?, title = ?,"
                        + " description = ?, default_hours = ?, taxable = ?,"
                        + " active = ?, track_id = ? WHERE labor_code_id = ?",
                        req.code().trim(), req.title().trim(),
                        req.description(), hoursOrNull(req.defaultHours()),
                        req.taxable() != null && req.taxable(),
                        req.active() == null || req.active(), track, id);
            } catch (java.sql.SQLException e) {
                throw PartService.duplicateOrInvariant(
                        "labor code", req.code(), e);
            }
            return null;
        });
    }

    private static void validateCode(CodeRequest req) {
        if (req == null || req.code() == null || req.code().isBlank()) {
            throw new net.errs.engine.ErrsException.Validation(
                    "labor code required");
        }
        if (req.title() == null || req.title().isBlank()) {
            throw new net.errs.engine.ErrsException.Validation(
                    "labor title required");
        }
        // QA F4 width contract: labor_codes.code VARCHAR(50),
        // title VARCHAR(200); overflow is a Validation, not a
        // database Invariant.
        cap(req.code().trim(), 50, "labor code");
        cap(req.title().trim(), 200, "labor title");
        // labor_codes.description is TEXT: 65535 BYTES under
        // utf8mb4 — overflow is MySQL 1406 -> Invariant 500 unless
        // capped here (fx-probe-labor-writes).
        capText(req.description(), 65535, "description");
        if (req.defaultHours() != null
                && req.defaultHours().signum() < 0) {
            throw new net.errs.engine.ErrsException.Validation(
                    "default hours must be >= 0");
        }
    }

    /** default_hours DECIMAL(10,3) entry width, rounded HALF_UP. */
    private static BigDecimal hoursOrNull(BigDecimal hours) {
        return hours == null ? null
                : Money.fitWidth(hours, 10, 3, "default hours");
    }

    private static String cap(String s, int max, String field) {
        if (s != null && s.length() > max) {
            throw new net.errs.engine.ErrsException.Validation(
                    field + " too long (max " + max + " characters)");
        }
        return s;
    }

    /** TEXT columns count BYTES (utf8mb4: up to 3 per character),
     *  never characters — cap the encoded length; null passes
     *  through (house QA-3/F4 pattern, PurchasingService). */
    private static String capText(String s, int maxBytes, String field) {
        if (s != null && s.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length
                > maxBytes) {
            throw new net.errs.engine.ErrsException.Validation(
                    field + " too long (max " + maxBytes + " bytes)");
        }
        return s;
    }

    private static void requireCode(java.sql.Connection conn, long id)
            throws java.sql.SQLException {
        Long n = net.errs.engine.EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM labor_codes WHERE labor_code_id = ?",
                rs -> rs.getLong(1), id);
        if (n == null || n == 0) {
            throw new net.errs.engine.ErrsException.Validation(
                    "unknown labor code id " + id);
        }
    }

    // ---- labor prices (per price level = legacy rate tier A-D) ----

    /** Grid columns for the Labor Prices list. */
    public static List<ListGrid.Column> priceColumns() {
        return List.of(
                new ListGrid.Column("code", "Labor Code", "text", "lc.code"),
                new ListGrid.Column("title", "Title", "text", "lc.title"),
                new ListGrid.Column("levelCode", "Price Level", "text",
                        "pl.code"),
                new ListGrid.Column("hourlyRate", "Hourly Rate", "number",
                        "lp.hourly_rate"));
    }

    /** Paged price list: COUNT and rows share ONE predicate, sorting
     *  applies before LIMIT, the (labor_code_id, price_level_id)
     *  primary key is the unique tie breaker. */
    public ListGrid.Page<PriceRow> pricePage(int page, int size,
                                             Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = priceColumns();
        var sort = ListGrid.sort(form, columns, "code");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "lp.labor_code_id, pl.price_level_id");
        String query = form.get("q") == null ? "" : form.get("q").trim();
        String predicate = " FROM labor_prices lp"
                + " JOIN labor_codes lc ON lc.labor_code_id ="
                + " lp.labor_code_id"
                + " JOIN price_levels pl ON pl.price_level_id ="
                + " lp.price_level_id"
                + " WHERE pl.shop_id = ? AND (? = '' OR lc.code LIKE"
                + " CONCAT(?, '%') OR lc.title LIKE CONCAT('%', ?, '%'))"
                + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        java.util.Collections.addAll(args, query, query, query);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<PriceRow> rows = net.errs.engine.EngineDb.queryList(conn,
                    "SELECT lp.labor_code_id, lc.code, lc.title,"
                    + " pl.price_level_id, pl.code, lp.hourly_rate"
                    + predicate + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new PriceRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getLong(4), rs.getString(5),
                            rs.getBigDecimal(6)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public java.util.List<PriceRow> prices(String q, int page, int size) {
        return priceRows(q, page, size, false);
    }

    // The HTML pager needs one extra row to distinguish a full last page.
    List<PriceRow> priceRows(String q, int page, int size, boolean lookAhead) {
        String query = q == null ? "" : q.trim();
        int p = Math.max(1, page);
        int s = Math.min(500, Math.max(1, size));
        return db.inTx(conn -> net.errs.engine.EngineDb.queryList(conn,
                "SELECT lp.labor_code_id, lc.code, lc.title,"
                + " pl.price_level_id, pl.code, lp.hourly_rate"
                + " FROM labor_prices lp"
                + " JOIN labor_codes lc ON lc.labor_code_id ="
                + " lp.labor_code_id"
                + " JOIN price_levels pl ON pl.price_level_id ="
                + " lp.price_level_id"
                + " WHERE pl.shop_id = ? AND (? = '' OR lc.code LIKE"
                + " CONCAT(?, '%') OR lc.title LIKE CONCAT('%', ?, '%'))"
                + " ORDER BY lc.code, pl.price_level_id LIMIT ? OFFSET ?",
                rs -> new PriceRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getLong(4), rs.getString(5),
                        rs.getBigDecimal(6)),
                shopId, query, query, query, lookAhead ? s + 1 : s, (long) (p - 1) * s));
    }

    /** Idempotent upsert: repeated identical submissions stay identical. */
    public void putPrice(long laborCodeId, String levelCode,
                         BigDecimal hourlyRate) {
        if (hourlyRate == null) {
            throw new net.errs.engine.ErrsException.Validation(
                    "hourly rate required");
        }
        if (hourlyRate.signum() < 0) {
            throw new net.errs.engine.ErrsException.Validation(
                    "hourly rate must be >= 0");
        }
        // QA F4 width contract: labor_prices.hourly_rate DECIMAL(19,4).
        final BigDecimal rate =
                Money.fitWidth(hourlyRate, 19, 4, "hourly rate");
        db.inTx(conn -> {
            requireCode(conn, laborCodeId);
            Long levelId = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT price_level_id FROM price_levels"
                    + " WHERE shop_id = ? AND code = ?",
                    rs -> rs.getLong(1), shopId, levelCode);
            if (levelId == null) {
                throw new net.errs.engine.ErrsException.Validation(
                        "unknown price level code: " + levelCode);
            }
            net.errs.engine.EngineDb.exec(conn,
                    "INSERT INTO labor_prices (labor_code_id,"
                    + " price_level_id, hourly_rate) VALUES (?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE hourly_rate ="
                    + " VALUES(hourly_rate)", laborCodeId, levelId, rate);
            return null;
        });
    }

    // ---- employee rate overview (read-only) ----

    /** Inner aggregate: one row per employee with shop-scoped rate
     *  statistics (work_order_labor is unscoped; another shop's WO lines
     *  for the same employee must not leak in). */
    private static final String EMPLOYEE_STATS =
            " SELECT e.employee_id, COALESCE(e.employee_code, '')"
            + " AS employee_code, e.first_name, e.last_name, e.active,"
            + " TRIM(CONCAT(e.first_name, ' ', e.last_name)) AS name,"
            + " COUNT(wl.work_order_labor_id) AS labor_lines,"
            + " MIN(wl.hourly_rate) AS min_rate, AVG(wl.hourly_rate)"
            + " AS avg_rate, MAX(wl.hourly_rate) AS max_rate"
            + " FROM employees e"
            + " LEFT JOIN work_order_labor wl"
            + " ON wl.employee_id = e.employee_id"
            + " AND EXISTS (SELECT 1 FROM work_orders wo"
            + " WHERE wo.work_order_id = wl.work_order_id"
            + " AND wo.shop_id = ?)"
            + " GROUP BY e.employee_id, e.employee_code, e.first_name,"
            + " e.last_name, e.active,"
            + " TRIM(CONCAT(e.first_name, ' ', e.last_name))";

    /** Grid columns for the Employee Rate Overview. Expressions target
     *  the derived stats table (alias t), never raw HTTP input. */
    public static List<ListGrid.Column> employeeColumns() {
        return List.of(
                new ListGrid.Column("employee", "Employee", "text", "t.name"),
                new ListGrid.Column("code", "Code", "text", "t.employee_code"),
                new ListGrid.Column("active", "Active", "text",
                        "CASE WHEN t.active THEN 'Y' ELSE 'N' END"),
                new ListGrid.Column("laborLines", "Labor Lines", "number",
                        "t.labor_lines"),
                new ListGrid.Column("minRate", "Min Rate", "number",
                        "t.min_rate"),
                new ListGrid.Column("avgRate", "Avg Rate", "number",
                        "t.avg_rate"),
                new ListGrid.Column("maxRate", "Max Rate", "number",
                        "t.max_rate"));
    }

    /** Paged rate overview: COUNT and rows share ONE predicate over the
     *  same derived stats table, sorting applies before LIMIT,
     *  employee_id is the unique tie breaker. Null rates stay null — the
     *  domain defines no zero for employees without labor lines. */
    public ListGrid.Page<EmployeeRow> employeePage(int page, int size,
                                                   Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = employeeColumns();
        var sort = ListGrid.sort(form, columns, "employee");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "t.employee_id");
        String derived = " FROM (" + EMPLOYEE_STATS + ") t WHERE 1=1"
                + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = net.errs.engine.EngineDb.querySingle(conn,
                    "SELECT COUNT(*)" + derived,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<EmployeeRow> rows = net.errs.engine.EngineDb.queryList(conn,
                    "SELECT t.employee_id, t.employee_code, t.first_name,"
                    + " t.last_name, t.active, t.labor_lines, t.min_rate,"
                    + " t.avg_rate, t.max_rate" + derived
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new EmployeeRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4),
                            rs.getBoolean(5), rs.getLong(6),
                            rs.getBigDecimal(7), rs.getBigDecimal(8),
                            rs.getBigDecimal(9)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    public java.util.List<EmployeeRow> employees() {
        return db.inTx(conn -> net.errs.engine.EngineDb.queryList(conn,
                " SELECT e.employee_id, e.employee_code, e.first_name,"
                + " e.last_name, e.active, COUNT(wl.work_order_labor_id),"
                + " MIN(wl.hourly_rate), AVG(wl.hourly_rate),"
                + " MAX(wl.hourly_rate) FROM employees e"
                + " LEFT JOIN work_order_labor wl"
                + " ON wl.employee_id = e.employee_id"
                // Rate stats cover only this shop's work orders:
                // work_order_labor is unscoped and another shop's WO
                // lines for the same employee would otherwise leak in.
                + " AND EXISTS (SELECT 1 FROM work_orders wo"
                + " WHERE wo.work_order_id = wl.work_order_id"
                + " AND wo.shop_id = ?)"
                + " GROUP BY e.employee_id, e.employee_code, e.first_name,"
                + " e.last_name, e.active ORDER BY e.last_name,"
                + " e.first_name",
                rs -> new EmployeeRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getBoolean(5),
                        rs.getLong(6), rs.getBigDecimal(7),
                        rs.getBigDecimal(8), rs.getBigDecimal(9)),
                shopId));
    }

    // ---- commission summary (frmCOMPartsLabor, 0023) ----

    /** One employee's commissioned-lines summary. employeeId is null
     *  for the (unattributed) row: commissioned lines whose legacy
     *  line-level EmployeeID was empty (snap20's only PComp row
     *  carries none). Amounts are engine-computed: labor totals
     *  round HALF-UP per line (kb/08 §2.2 LaborTotal), parts totals
     *  are quantity x price (qryEmpComParts currencytozero). */
    public record CommissionRow(Long employeeId, String employeeCode,
                                String name, long laborLines,
                                BigDecimal laborCommission,
                                long partLines, BigDecimal partCommission) {
        public BigDecimal total() {
            return laborCommission.add(partCommission);
        }
    }

    /** The summary plus its report-footer grand totals (rptCOMLabor /
     *  rptCOMPart footers, corpus 40179-40350). */
    public record CommissionSummary(java.util.List<CommissionRow> rows,
                                    BigDecimal laborCommission,
                                    BigDecimal partCommission) {
        public BigDecimal total() {
            return laborCommission.add(partCommission);
        }
    }

    /** The summary query as (sql, args) — exposed so the portable
     *  H2GridSqlCompatTest can execute the REAL fragment against the
     *  H2 MODE=MySQL dialect, not a mirror. */
    public record CommissionSql(String sql, java.util.List<Object> args) {}

    /**
     * Build the commission summary query. Legacy semantics (kb corpus):
     * qryEmpComLabor filters "LComp=-1 AND LCompDate Between
     * txtEmpSumFrom And txtEmpSumTo" (kb/05-query-sql.sql:433);
     * qryEmpComParts filters "PComp=-1" ONLY — no date predicate
     * (:434) — so parts commissions span all periods. Attribution is
     * the line-level EmployeeID on both tables. The Between window is
     * day-inclusive (from 00:00 up to excluding to+1day 00:00) and a
     * null bound widens that side. Shop isolation: work_order_labor /
     * work_order_parts are unscoped, so every line must hang off a
     * work order of THIS shop (the EMPLOYEE_STATS pattern). Typed
     * binds only — no string literals inside the SQL functions.
     */
    public static CommissionSql commissionSummarySql(
            java.time.LocalDate from, java.time.LocalDate to,
            Long employeeId, long shopId) {
        StringBuilder sql = new StringBuilder()
                .append(" SELECT e.employee_id,"
                + " COALESCE(e.employee_code, '') AS employee_code,"
                + " CASE WHEN e.employee_id IS NULL"
                + " THEN '(unattributed)' ELSE TRIM(CONCAT(e.first_name,"
                + " ' ', e.last_name)) END AS name,"
                + " x.labor_lines, x.labor_commission, x.part_lines,"
                + " x.part_commission"
                + " FROM (SELECT agg.eid, SUM(agg.labor_lines)"
                + " AS labor_lines, SUM(agg.labor_commission)"
                + " AS labor_commission, SUM(agg.part_lines)"
                + " AS part_lines, SUM(agg.part_commission)"
                + " AS part_commission FROM (")
                .append(" SELECT COALESCE(wl.employee_id, 0) AS eid,"
                + " COUNT(*) AS labor_lines,"
                + " COALESCE(SUM(ROUND(COALESCE(wl.estimated_hours, 0)"
                + " * COALESCE(wl.hourly_rate, 0), 2)), 0)"
                + " AS labor_commission, 0 AS part_lines,"
                + " 0 AS part_commission FROM work_order_labor wl"
                + " WHERE wl.lcomp = TRUE AND EXISTS (SELECT 1 FROM"
                + " work_orders wo WHERE wo.work_order_id ="
                + " wl.work_order_id AND wo.shop_id = ?)");
        java.util.List<Object> args = new ArrayList<>();
        args.add(shopId);
        if (from != null) {
            sql.append(" AND wl.lcomp_date >= ?");
            args.add(java.sql.Timestamp.valueOf(from.atStartOfDay()));
        }
        if (to != null) {
            sql.append(" AND wl.lcomp_date < ?");
            args.add(java.sql.Timestamp
                    .valueOf(to.plusDays(1).atStartOfDay()));
        }
        sql.append(" GROUP BY COALESCE(wl.employee_id, 0)")
                .append(" UNION ALL")
                .append(" SELECT COALESCE(wp.employee_id, 0), 0, 0,"
                + " COUNT(*),"
                + " COALESCE(SUM(ROUND(COALESCE(wp.quantity, 0)"
                + " * COALESCE(wp.unit_price, 0), 2)), 0)"
                + " FROM work_order_parts wp"
                + " WHERE wp.pcomp = TRUE AND EXISTS (SELECT 1 FROM"
                + " work_orders wo WHERE wo.work_order_id ="
                + " wp.work_order_id AND wo.shop_id = ?)");
        args.add(shopId);
        sql.append(" GROUP BY COALESCE(wp.employee_id, 0)")
                .append(" ) agg GROUP BY agg.eid")
                .append(" ) x LEFT JOIN employees e"
                + " ON e.employee_id = x.eid");
        if (employeeId != null) {
            // cboEmpSum narrows to one employee; the (unattributed)
            // eid=0 sentinel never matches a real employee id.
            sql.append(" WHERE e.employee_id = ?");
            args.add(employeeId);
        }
        sql.append(" ORDER BY CASE WHEN e.employee_id IS NULL"
                + " THEN 1 ELSE 0 END, 3, e.employee_id");
        return new CommissionSql(sql.toString(), args);
    }

    /** Employee commission summary for the frmCOMPartsLabor surface
     *  (read-only; migration 0023 columns). */
    public CommissionSummary commissionSummary(java.time.LocalDate from,
                                               java.time.LocalDate to,
                                               Long employeeId) {
        CommissionSql q = commissionSummarySql(from, to, employeeId,
                shopId);
        return db.inTx(conn -> {
            java.util.List<CommissionRow> rows =
                    net.errs.engine.EngineDb.queryList(conn, q.sql(),
                            rs -> new CommissionRow(
                                    rs.getObject(1) == null
                                            ? null : rs.getLong(1),
                                    rs.getString(2), rs.getString(3),
                                    rs.getLong(4), rs.getBigDecimal(5),
                                    rs.getLong(6), rs.getBigDecimal(7)),
                            q.args().toArray());
            BigDecimal labor = BigDecimal.ZERO;
            BigDecimal parts = BigDecimal.ZERO;
            for (CommissionRow r : rows) {
                labor = labor.add(r.laborCommission());
                parts = parts.add(r.partCommission());
            }
            return new CommissionSummary(rows, labor, parts);
        });
    }

    /** Shop price levels, for form selects. */
    public java.util.List<PartService.LevelRow> levels() {
        return db.inTx(conn -> net.errs.engine.EngineDb.queryList(conn,
                "SELECT price_level_id, code, description FROM price_levels"
                + " WHERE shop_id = ? ORDER BY price_level_id",
                rs -> new PartService.LevelRow(rs.getLong(1),
                        rs.getString(2), rs.getString(3)), shopId));
    }

    /** Labor codes for form selects. */
    public java.util.List<CodeRow> allCodes() {
        return db.inTx(conn -> net.errs.engine.EngineDb.queryList(conn,
                "SELECT labor_code_id, code, title, description,"
                + " default_hours, taxable, active FROM labor_codes"
                + " ORDER BY code",
                rs -> new CodeRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getBoolean(6),
                        rs.getBoolean(7), null, null)));
    }

    /** Legacy frmQELaborTypeSearch (corpus 19856-19990: txtLaborType
     *  "Labor Type ID" / txtTitle "Labor Type Search By" + cmdSearch
     *  over lstMatches): the in-flow labor-type fragment search on the
     *  QE line form. An empty fragment keeps the full catalog. */
    public java.util.List<CodeRow> codeSearch(String q, int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return db.inTx(conn -> net.errs.engine.EngineDb.queryList(conn,
                "SELECT labor_code_id, code, title, description,"
                + " default_hours, taxable, active FROM labor_codes"
                + " WHERE (? = '' OR code LIKE ? OR title LIKE ?)"
                + " ORDER BY code LIMIT ?",
                rs -> new CodeRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), rs.getBoolean(6),
                        rs.getBoolean(7), null, null),
                like, like, like, limit));
    }

}
package net.errs.internal.canned;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import net.errs.internal.util.Boundary;
import org.springframework.stereotype.Service;

/** Canned jobs (labor/part templates) read-write views. */
@Service
public class CannedJobsService {

    private final DataSource ds;
    private final EngineHolder engines;

    public CannedJobsService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    /** List canned jobs with search. */
    public List<Map<String, Object>> list(String q, int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT j.canned_job_id, j.code, j.name,"
                + " j.manufacturer, j.model, j.active,"
                + " (SELECT COUNT(*) FROM canned_job_lines l"
                + " WHERE l.canned_job_id = j.canned_job_id) AS line_count"
                + " FROM canned_jobs j"
                + " WHERE (j.code LIKE ? OR j.name LIKE ?)"
                + " AND j.active = TRUE"
                + " ORDER BY j.name LIMIT ?",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("name", rs.getString(3));
                    m.put("manufacturer", rs.getString(4));
                    m.put("model", rs.getString(5));
                    m.put("active", rs.getBoolean(6));
                    m.put("lineCount", rs.getInt(7));
                    return m;
                }, like, like, limit));
    }

    private static final String LINE_COUNT =
            "(SELECT COUNT(*) FROM canned_job_lines l"
            + " WHERE l.canned_job_id = j.canned_job_id)";

    /** Shared list grid columns for the canned datasheet. Canned jobs
     *  are global reference data (no shop column); the primary key
     *  stays a routing value and tie breaker only. */
    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("code", "Code", "text",
                        "COALESCE(j.code, '')"),
                new ListGrid.Column("name", "Name", "text", "j.name"),
                new ListGrid.Column("manufacturer", "Manufacturer", "text",
                        "COALESCE(j.manufacturer, '')"),
                new ListGrid.Column("model", "Model", "text",
                        "COALESCE(j.model, '')"),
                new ListGrid.Column("lines", "Lines", "number", LINE_COUNT),
                new ListGrid.Column("active", "Active", "text",
                        "CASE WHEN j.active THEN 'Y' ELSE 'N' END"));
    }

    /** One page of canned jobs. The legacy q search and the active
     *  dropdown feed ONE predicate shared by the count and the row
     *  query; sorting applies before LIMIT with the job id as the
     *  unique tie breaker. */
    public ListGrid.Page<Map<String, Object>> gridPage(String q,
                                                       String active,
                                                       int page, int size,
                                                       Map<String, String> form) {
        String act = active == null ? "" : active.trim();
        if (!List.of("", "active", "inactive").contains(act)) {
            throw new ErrsException.Validation(
                    "unknown active filter: " + active);
        }
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = listColumns();
        var sort = ListGrid.sort(form, columns, "name");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "j.canned_job_id");
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        String predicate = " WHERE (COALESCE(j.code, '') LIKE ? ESCAPE '!'"
                + " OR COALESCE(j.name, '') LIKE ? ESCAPE '!')"
                + ("active".equals(act) ? " AND j.active = TRUE"
                : "inactive".equals(act) ? " AND j.active = FALSE" : "")
                + filters.sql();
        List<Object> args = new ArrayList<>(List.of(like, like));
        args.addAll(filters.args());
        String base = " FROM canned_jobs j" + predicate;
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)" + base,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    "SELECT j.canned_job_id, j.code, j.name,"
                    + " j.manufacturer, j.model, j.active,"
                    + " " + LINE_COUNT + " AS line_count" + base
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    CannedJobsService::mapRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    private static Map<String, Object> mapRow(ResultSet rs)
            throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong(1));
        m.put("code", rs.getString(2));
        m.put("name", rs.getString(3));
        m.put("manufacturer", rs.getString(4));
        m.put("model", rs.getString(5));
        m.put("active", rs.getBoolean(6));
        m.put("lineCount", rs.getInt(7));
        return m;
    }

    /** Canned job detail with lines. */
    public Map<String, Object> detail(long cannedJobId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT canned_job_id, code, name, description,"
                    + " manufacturer, model, year_from, year_to, active"
                    + " FROM canned_jobs WHERE canned_job_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("code", rs.getString(2));
                        m.put("name", rs.getString(3));
                        m.put("description", rs.getString(4));
                        m.put("manufacturer", rs.getString(5));
                        m.put("model", rs.getString(6));
                        m.put("yearFrom", rs.getObject(7));
                        m.put("yearTo", rs.getObject(8));
                        m.put("active", rs.getBoolean(9));
                        return m;
                    }, cannedJobId);
            if (head == null) {
                throw new ErrsException.NotFound(
                        "canned job not found: " + cannedJobId);
            }
            head.put("lines", EngineDb.queryList(conn,
                    "SELECT l.canned_job_line_id, l.line_number,"
                    + " l.line_kind, l.description, l.quantity,"
                    + " l.unit_price_override,"
                    + " COALESCE(p.part_number, '') AS part_number,"
                    + " COALESCE(lc.code, '') AS labor_code,"
                    + " l.part_id, l.labor_code_id"
                    + " FROM canned_job_lines l"
                    + " LEFT JOIN parts p ON p.part_id = l.part_id"
                    + " LEFT JOIN labor_codes lc"
                    + " ON lc.labor_code_id = l.labor_code_id"
                    + " WHERE l.canned_job_id = ?"
                    + " ORDER BY l.line_number",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("line", rs.getInt(2));
                        m.put("kind", rs.getString(3));
                        m.put("description", rs.getString(4));
                        m.put("quantity", rs.getBigDecimal(5));
                        m.put("priceOverride", rs.getBigDecimal(6));
                        m.put("partNumber", rs.getString(7));
                        m.put("laborCode", rs.getString(8));
                        m.put("partId", rs.getObject(9));
                        m.put("laborCodeId", rs.getObject(10));
                        return m;
                    }, cannedJobId));
            // legacy frmCannedTotals: total band = sum of
            // qty * unit_price_override (the only price source the
            // canned schema carries)
            java.math.BigDecimal total = java.math.BigDecimal.ZERO;
            for (Map<String, Object> l : (List<Map<String, Object>>)
                    head.get("lines")) {
                java.math.BigDecimal q =
                        (java.math.BigDecimal) l.get("quantity");
                java.math.BigDecimal p =
                        (java.math.BigDecimal) l.get("priceOverride");
                if (q != null && p != null) {
                    total = total.add(q.multiply(p));
                }
            }
            head.put("total", total);
            return head;
        });
    }

    /** Legacy frmCannedPartsBlowUp / frmCannedLaborBlowUp: a window
     *  showing only the part (or labor) lines of a canned job. Head
     *  plus the filtered lines and their subtotal — same price source
     *  as frmCannedTotals (qty x unit_price_override). */
    public Map<String, Object> blowUp(long cannedJobId, String kind) {
        Map<String, Object> head = detail(cannedJobId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines =
                (List<Map<String, Object>>) head.get("lines");
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        java.math.BigDecimal subtotal = java.math.BigDecimal.ZERO;
        for (Map<String, Object> l : lines) {
            if (!kind.equals(l.get("kind"))) {
                continue;
            }
            rows.add(l);
            java.math.BigDecimal q =
                    (java.math.BigDecimal) l.get("quantity");
            java.math.BigDecimal p =
                    (java.math.BigDecimal) l.get("priceOverride");
            if (q != null && p != null) {
                subtotal = subtotal.add(q.multiply(p));
            }
        }
        head.put("blowUpKind", kind);
        head.put("blowUpLines", rows);
        head.put("subtotal", subtotal);
        return head;
    }

    /** Legacy frmCannedListDelete: soft-delete a canned job
     *  (schema's active flag; list()/pickers filter active=TRUE).
     *  A stale id 404s instead of reporting success for no row. */
    public void deactivate(long cannedJobId) {
        try (Connection conn = ds.getConnection();
             java.sql.PreparedStatement ps = conn.prepareStatement(
                     "UPDATE canned_jobs SET active = FALSE"
                     + " WHERE canned_job_id = ?")) {
            ps.setLong(1, cannedJobId);
            if (ps.executeUpdate() == 0) {
                throw new ErrsException.NotFound(
                        "canned job not found: " + cannedJobId);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "canned deactivate failed", e);
        }
    }

    /** Create or update canned job. */
    public long saveCannedJob(Map<String, String> form) {
        String name = form.get("name");
        if (name == null || name.isBlank()) {
            throw new ErrsException.Validation("name required");
        }
        Long id = Boundary.idOrNull(form.get("cannedJobId"),
                "cannedJobId");
        try (Connection conn = ds.getConnection()) {
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO canned_jobs (code, name,"
                        + " description, manufacturer, model,"
                        + " year_from, year_to, active)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        form.get("code"), name, form.get("description"),
                        form.get("manufacturer"), form.get("model"),
                        year(form.get("yearFrom")),
                        year(form.get("yearTo")),
                        Boolean.parseBoolean(
                                form.getOrDefault("active", "true")));
            }
            try (java.sql.PreparedStatement ps = conn.prepareStatement(
                    "UPDATE canned_jobs SET code = ?, name = ?,"
                    + " description = ?, manufacturer = ?,"
                    + " model = ?, year_from = ?, year_to = ?,"
                    + " active = ? WHERE canned_job_id = ?")) {
                ps.setString(1, form.get("code"));
                ps.setString(2, name);
                ps.setString(3, form.get("description"));
                ps.setString(4, form.get("manufacturer"));
                ps.setString(5, form.get("model"));
                Integer yf = year(form.get("yearFrom"));
                if (yf == null) {
                    ps.setNull(6, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(6, yf);
                }
                Integer yt = year(form.get("yearTo"));
                if (yt == null) {
                    ps.setNull(7, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(7, yt);
                }
                ps.setBoolean(8, Boolean.parseBoolean(
                        form.getOrDefault("active", "true")));
                ps.setLong(9, id);
                // The UPDATE is the existence check: a stale id from
                // a deleted tab 404s instead of saving nothing.
                if (ps.executeUpdate() == 0) {
                    throw new ErrsException.NotFound(
                            "canned job not found: " + id);
                }
            }
            return id;
        } catch (SQLException e) {
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                throw new ErrsException.Duplicate(
                        "canned job code already exists: "
                        + form.get("code"));
            }
            throw new ErrsException.Invariant(
                    "canned job save failed", e);
        }
    }

    /** Add line to canned job. Kind and quantity are validated
     *  against the schema constraints (ck_canned_job_line_kind /
     *  _qty) so bad input 400s instead of tripping the CHECK/FK as
     *  an Invariant 500; a missing job 404s instead of orphaning. */
    public long addLine(long cannedJobId, Map<String, String> form) {
        String kind = form.get("kind");
        if (kind == null || !List.of("part", "labor", "sublet", "fee")
                .contains(kind)) {
            throw new ErrsException.Validation(
                    "line kind must be part/labor/sublet/fee");
        }
        java.math.BigDecimal quantity;
        try {
            quantity = new java.math.BigDecimal(
                    form.getOrDefault("quantity", "1").trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "line quantity must be a number");
        }
        if (quantity.signum() <= 0) {
            throw new ErrsException.Validation(
                    "line quantity must be greater than zero");
        }
        try (Connection conn = ds.getConnection()) {
            Long exists = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM canned_jobs"
                    + " WHERE canned_job_id = ?",
                    rs -> rs.getLong(1), cannedJobId);
            if (exists == null || exists == 0) {
                throw new ErrsException.NotFound(
                        "canned job not found: " + cannedJobId);
            }
            Long partId = Boundary.idOrNull(form.get("partId"), "partId");
            Long laborCodeId = Boundary.idOrNull(form.get("laborCodeId"),
                    "laborCodeId");
            if (partId != null) {
                requireRef(conn, "parts", "part_id", partId, "part");
            }
            if (laborCodeId != null) {
                requireRef(conn, "labor_codes", "labor_code_id",
                        laborCodeId, "labor code");
            }
            Integer max = EngineDb.querySingle(conn,
                    "SELECT MAX(line_number) FROM canned_job_lines"
                    + " WHERE canned_job_id = ?",
                    rs -> rs.getInt(1), cannedJobId);
            return EngineDb.insertReturnKey(conn,
                    "INSERT INTO canned_job_lines (canned_job_id,"
                    + " line_number, line_kind, part_id, labor_code_id,"
                    + " description, quantity, unit_price_override)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    cannedJobId, (max == null ? 0 : max) + 1,
                    kind, partId, laborCodeId,
                    form.get("description"),
                    quantity,
                    Boundary.moneyOrNull(form.get("priceOverride"),
                            "priceOverride"));
        } catch (SQLException e) {
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                // uq_canned_job_line: a concurrent add won the
                // line-number race — the caller can retry.
                throw new ErrsException.Duplicate(
                        "canned job line number conflict: " + cannedJobId);
            }
            throw new ErrsException.Invariant(
                    "canned job line add failed", e);
        }
    }

    /** Copy canned job lines to a work order. */
    public void copyToWorkOrder(long cannedJobId, long woId) {
        var job = detail(cannedJobId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines =
                (List<Map<String, Object>>) job.get("lines");
        if (lines == null || lines.isEmpty()) {
            throw new ErrsException.Validation(
                    "canned job has no lines");
        }
        for (Map<String, Object> line : lines) {
            String kind = (String) line.get("kind");
            if ("labor".equals(kind)) {
                engines.engine().workOrders().addLabor(woId,
                        (String) line.get("description"),
                        (java.math.BigDecimal) line.get("quantity"),
                        line.get("priceOverride") == null
                                ? new java.math.BigDecimal("0")
                                : (java.math.BigDecimal)
                                        line.get("priceOverride"),
                        false, null, null, false);
            } else {
                // WO copy keeps description-only lines (no catalog
                // partId): legacy canned copy does not drive the
                // on-hand policy; inventory movement happens at
                // pick/issue time (kb/06).
                engines.engine().workOrders().addPart(woId,
                        null,
                        null,
                        (String) line.get("description"),
                        (java.math.BigDecimal) line.get("quantity"),
                        line.get("priceOverride") == null
                                ? new java.math.BigDecimal("0")
                                : (java.math.BigDecimal)
                                        line.get("priceOverride"),
                        null, null, null, null, false, false);
            }
        }
    }

    /** Legacy frmCannedSelect (Select Canned Job dialog, capture
     *  vm/shots/select-canned-job-legacy.png): the listbox rows are
     *  the canned header plus one total per line kind — legacy
     *  qryCannedList carries Parts/Labor columns from
     *  qryCannedTotals (corpus:39730). The two price columns in the
     *  capture are therefore PARTS total and LABOR total (verified
     *  against the DB: 161991PMIA 195.41/540.00 etc.), not cost vs
     *  retail — the canned schema carries a single price per line
     *  (unit_price_override, the legacy sell price tblCanedParts.
     *  Price / tblCanedLabor.LaborRate). Search For filters the
     *  description contains (corpus:81719 frmCannedSelect txtFind
     *  predicate); rows sort by Name (qryCannedList ORDER BY Name).
     *  Totals use the ERRS canned price source: qty x
     *  unit_price_override per kind, same as frmCannedTotals. */
    public List<Map<String, Object>> selectRows(String q, int limit) {
        String like = "%" + escapeLike(q == null ? "" : q.trim()) + "%";
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT j.canned_job_id, j.code, COALESCE(j.description, ''),"
                + " j.name,"
                + " TRIM(CONCAT(COALESCE(j.manufacturer, ''), ' ',"
                + " COALESCE(j.model, ''))),"
                + " COALESCE((SELECT SUM(l.quantity * l.unit_price_override)"
                + " FROM canned_job_lines l WHERE l.canned_job_id ="
                + " j.canned_job_id AND l.line_kind = 'part'), 0),"
                + " COALESCE((SELECT SUM(l.quantity * l.unit_price_override)"
                + " FROM canned_job_lines l WHERE l.canned_job_id ="
                + " j.canned_job_id AND l.line_kind = 'labor'), 0)"
                + " FROM canned_jobs j"
                + " WHERE j.active = TRUE"
                + " AND COALESCE(j.description, '') LIKE ? ESCAPE '!'"
                + " ORDER BY j.name LIMIT ?",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("description", rs.getString(3));
                    m.put("name", rs.getString(4));
                    m.put("equipment", rs.getString(5));
                    m.put("partsTotal", rs.getBigDecimal(6));
                    m.put("laborTotal", rs.getBigDecimal(7));
                    return m;
                }, like, Math.min(limit, 500)));
    }

    /** LIKE wildcard escape for the ESCAPE '!' predicate (the %/_ in
     *  a typed search term must match literally). */
    private static String escapeLike(String v) {
        return v.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /** Legacy frmWODetail txtCannedQC (corpus:32615 field, 83226 row
     *  source keyed on tblCaned*.CanedID): the Canned Job Quick Code
     *  field carries the canned job's code — the importer maps the
     *  legacy CanedID verbatim into canned_jobs.code — and applying
     *  it copies the job's lines onto the work order exactly like the
     *  Select Canned Job dialog's Accept (same copyToWorkOrder
     *  surface). An unknown or deactivated code is a 400, never a
     *  silent no-op (F8: a zero-row lookup must not read as success). */
    public void applyByCode(long woId, String code) {
        if (code == null || code.isBlank()) {
            throw new ErrsException.Validation(
                    "canned job code required");
        }
        String trimmed = code.trim();
        Long id;
        try (Connection conn = ds.getConnection()) {
            id = EngineDb.querySingle(conn,
                    "SELECT canned_job_id FROM canned_jobs"
                    + " WHERE code = ? AND active = TRUE",
                    rs -> rs.getLong(1), trimmed);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "canned code lookup failed", e);
        }
        if (id == null) {
            throw new ErrsException.Validation(
                    "canned job code not found: " + trimmed);
        }
        copyToWorkOrder(id, woId);
    }

    /** Legacy frmCannedSelectQE: copy a canned job's lines onto a
     *  quick estimate (same line mapping as copyToWorkOrder). */
    public void copyToEstimate(long cannedJobId, long estimateId) {
        var job = detail(cannedJobId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines =
                (List<Map<String, Object>>) job.get("lines");
        if (lines == null || lines.isEmpty()) {
            throw new ErrsException.Validation(
                    "canned job has no lines");
        }
        for (Map<String, Object> line : lines) {
            String kind = (String) line.get("kind");
            Long partId = ((Number) line.get("partId")) == null
                    ? null
                    : ((Number) line.get("partId")).longValue();
            Long laborCodeId =
                    ((Number) line.get("laborCodeId")) == null
                            ? null
                            : ((Number) line.get("laborCodeId"))
                                    .longValue();
            engines.engine().estimates().addLine(estimateId,
                    new net.errs.engine.estimate.EstimateService.Line(
                            "labor".equals(kind) ? "labor" : "part",
                            partId, laborCodeId,
                            (String) line.get("description"),
                            (java.math.BigDecimal) line.get("quantity"),
                            line.get("priceOverride") == null
                                    ? new java.math.BigDecimal("0")
                                    : (java.math.BigDecimal)
                                            line.get("priceOverride"),
                            false));
        }
    }

    /** FK edge check (FIXES-FK): canned_job_lines.part_id /
     *  .labor_code_id are validated before insert so a dangling ref
     *  is a 400 Validation, never a fk_canned_lines_* Invariant 500. */
    private static void requireRef(Connection conn, String table,
                                   String column, long id, String what)
            throws SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM " + table + " WHERE " + column
                + " = ?", rs -> rs.getLong(1), id);
        if (n == null || n == 0) {
            throw new ErrsException.Validation(
                    "unknown " + what + " id " + id);
        }
    }

    /** Optional year field: blank -> null, malformed -> Validation
     *  (was an unguarded Integer.parseInt -> 500). */
    private static Integer year(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(v.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "year must be a number: " + v);
        }
    }
}
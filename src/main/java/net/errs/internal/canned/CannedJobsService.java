package net.errs.internal.canned;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.engine.EngineHolder;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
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

    /** Legacy frmCannedListDelete: soft-delete a canned job
     *  (schema's active flag; list()/pickers filter active=TRUE). */
    public void deactivate(long cannedJobId) {
        try (Connection conn = ds.getConnection()) {
            EngineDb.exec(conn, "UPDATE canned_jobs SET active = FALSE"
                    + " WHERE canned_job_id = ?", cannedJobId);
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
        Long id = form.get("cannedJobId") == null
                || form.get("cannedJobId").isBlank()
                ? null : Long.parseLong(form.get("cannedJobId"));
        try (Connection conn = ds.getConnection()) {
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO canned_jobs (code, name,"
                        + " description, manufacturer, model,"
                        + " year_from, year_to, active)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        form.get("code"), name, form.get("description"),
                        form.get("manufacturer"), form.get("model"),
                        form.get("yearFrom") == null
                                || form.get("yearFrom").isBlank()
                                ? null : Integer.parseInt(
                                        form.get("yearFrom")),
                        form.get("yearTo") == null
                                || form.get("yearTo").isBlank()
                                ? null : Integer.parseInt(
                                        form.get("yearTo")),
                        Boolean.parseBoolean(
                                form.getOrDefault("active", "true")));
            }
            EngineDb.exec(conn,
                    "UPDATE canned_jobs SET code = ?, name = ?,"
                    + " description = ?, manufacturer = ?,"
                    + " model = ?, year_from = ?, year_to = ?,"
                    + " active = ? WHERE canned_job_id = ?",
                    form.get("code"), name, form.get("description"),
                    form.get("manufacturer"), form.get("model"),
                    form.get("yearFrom") == null
                            || form.get("yearFrom").isBlank()
                            ? null : Integer.parseInt(
                                    form.get("yearFrom")),
                    form.get("yearTo") == null
                            || form.get("yearTo").isBlank()
                            ? null : Integer.parseInt(
                                    form.get("yearTo")),
                    Boolean.parseBoolean(
                            form.getOrDefault("active", "true")),
                    id);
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

    /** Add line to canned job. */
    public long addLine(long cannedJobId, Map<String, String> form) {
        try (Connection conn = ds.getConnection()) {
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
                    form.get("kind"),
                    form.get("partId") == null
                            || form.get("partId").isBlank()
                            ? null : Long.parseLong(
                                    form.get("partId")),
                    form.get("laborCodeId") == null
                            || form.get("laborCodeId").isBlank()
                            ? null : Long.parseLong(
                                    form.get("laborCodeId")),
                    form.get("description"),
                    new java.math.BigDecimal(
                            form.getOrDefault("quantity", "1")),
                    form.get("priceOverride") == null
                            || form.get("priceOverride").isBlank()
                            ? null : new java.math.BigDecimal(
                                    form.get("priceOverride")));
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
}
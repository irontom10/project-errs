package net.errs.internal.employees;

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

/** Employees, time entries, appointments (read-write views). */
@Service
public class EmployeesService {

    private final DataSource ds;
    private final EngineHolder engines;

    public EmployeesService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    /** List employees with search + pagination. */
    public List<Map<String, Object>> list(String q, int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT employee_id, employee_code,"
                + " CONCAT(first_name, ' ', last_name) AS name,"
                + " phone, hire_date, termination_date, active"
                + " FROM employees"
                + " WHERE (employee_code LIKE ? OR first_name LIKE ?"
                + " OR last_name LIKE ?) AND active = TRUE"
                + " ORDER BY name LIMIT ?",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("code", rs.getString(2));
                    m.put("name", rs.getString(3));
                    m.put("phone", rs.getString(4));
                    m.put("hireDate", rs.getString(5));
                    m.put("terminationDate", rs.getString(6));
                    m.put("active", rs.getBoolean(7));
                    return m;
                }, like, like, like, limit));
    }

    /** Employee detail with time entries and appointments. */
    public Map<String, Object> detail(long employeeId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT employee_id, employee_code,"
                    + " CONCAT(first_name, ' ', last_name) AS name,"
                    + " email, phone, hire_date, termination_date, active"
                    + " FROM employees WHERE employee_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("code", rs.getString(2));
                        m.put("name", rs.getString(3));
                        m.put("email", rs.getString(4));
                        m.put("phone", rs.getString(5));
                        m.put("hireDate", rs.getString(6));
                        m.put("terminationDate", rs.getString(7));
                        m.put("active", rs.getBoolean(8));
                        return m;
                    }, employeeId);
            if (head == null) {
                throw new ErrsException.Validation(
                        "employee not found: " + employeeId);
            }
            head.put("timeEntries", EngineDb.queryList(conn,
                    "SELECT t.time_entry_id, t.entry_kind,"
                    + " t.started_at, t.ended_at, COALESCE(t.notes, ''),"
                    + " w.work_order_number"
                    + " FROM time_entries t"
                    + " LEFT JOIN work_orders w"
                    + " ON w.work_order_id = t.work_order_id"
                    + " WHERE t.employee_id = ?"
                    + " ORDER BY t.started_at DESC LIMIT 100",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("kind", rs.getString(2));
                        m.put("started", rs.getString(3));
                        m.put("ended", rs.getString(4));
                        m.put("notes", rs.getString(5));
                        m.put("woNumber", rs.getString(6));
                        return m;
                    }, employeeId));
            head.put("appointments", EngineDb.queryList(conn,
                    "SELECT a.appointment_id, a.starts_at,"
                    + " a.expected_minutes, a.status,"
                    + " COALESCE(a.notes, ''),"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))) AS customer"
                    + " FROM appointments a"
                    + " JOIN customers c ON c.customer_id = a.customer_id"
                    + " WHERE a.assigned_employee_id = ?"
                    + " ORDER BY a.starts_at DESC LIMIT 50",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("startsAt", rs.getString(2));
                        m.put("minutes", rs.getInt(3));
                        m.put("status", rs.getString(4));
                        m.put("notes", rs.getString(5));
                        m.put("customer", rs.getString(6));
                        return m;
                    }, employeeId));
            return head;
        });
    }

    /** Create or update employee. */
    public long saveEmployee(Map<String, String> form) {
        String code = form.get("code");
        String first = form.get("firstName");
        String last = form.get("lastName");
        if (first == null || first.isBlank()
                || last == null || last.isBlank()) {
            throw new ErrsException.Validation(
                    "first and last name required");
        }
        Long id = form.get("employeeId") == null
                || form.get("employeeId").isBlank()
                ? null : Long.parseLong(form.get("employeeId"));
        try (Connection conn = ds.getConnection()) {
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO employees (employee_code,"
                        + " first_name, last_name, email, phone,"
                        + " hire_date, termination_date, active)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                        code, first, last, form.get("email"),
                        form.get("phone"),
                        form.get("hireDate") == null
                                || form.get("hireDate").isBlank()
                                ? null : form.get("hireDate"),
                        form.get("terminationDate") == null
                                || form.get("terminationDate").isBlank()
                                ? null : form.get("terminationDate"),
                        Boolean.parseBoolean(
                                form.getOrDefault("active", "true")));
            }
            EngineDb.exec(conn,
                    "UPDATE employees SET employee_code = ?,"
                    + " first_name = ?, last_name = ?, email = ?,"
                    + " phone = ?, hire_date = ?, termination_date = ?,"
                    + " active = ? WHERE employee_id = ?",
                    code, first, last, form.get("email"),
                    form.get("phone"),
                    form.get("hireDate") == null
                            || form.get("hireDate").isBlank()
                            ? null : form.get("hireDate"),
                    form.get("terminationDate") == null
                            || form.get("terminationDate").isBlank()
                            ? null : form.get("terminationDate"),
                    Boolean.parseBoolean(
                            form.getOrDefault("active", "true")),
                    id);
            return id;
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) {
                throw new ErrsException.Duplicate(
                        "employee code already exists: " + code);
            }
            throw new ErrsException.Invariant("employee save failed", e);
        }
    }

    /** Create appointment. */
    public long createAppointment(Map<String, String> form) {
        Long employeeId = form.get("employeeId") == null
                || form.get("employeeId").isBlank()
                ? null : Long.parseLong(form.get("employeeId"));
        Long customerId = form.get("customerId") == null
                || form.get("customerId").isBlank()
                ? null : Long.parseLong(form.get("customerId"));
        if (customerId == null) {
            throw new ErrsException.Validation("customer required");
        }
        try (Connection conn = ds.getConnection()) {
            return EngineDb.insertReturnKey(conn,
                    "INSERT INTO appointments (shop_id, customer_id,"
                    + " asset_id, assigned_employee_id, starts_at,"
                    + " expected_minutes, status, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, 'scheduled', ?)",
                    engines.engine().config().shopId(), customerId,
                    form.get("assetId") == null
                            || form.get("assetId").isBlank()
                            ? null : Long.parseLong(form.get("assetId")),
                    employeeId,
                    java.sql.Timestamp.valueOf(
                            java.time.LocalDateTime.parse(
                                    form.get("startsAt"))),
                    form.get("minutes") == null
                            || form.get("minutes").isBlank()
                            ? null : Integer.parseInt(
                                    form.get("minutes")),
                    form.get("notes"));
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "appointment create failed", e);
        }
    }

    /** Cancel appointment. */
    public void cancelAppointment(long appointmentId) {
        try (Connection conn = ds.getConnection()) {
            EngineDb.exec(conn,
                    "UPDATE appointments SET status = 'cancelled'"
                    + " WHERE appointment_id = ?",
                    appointmentId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "appointment cancel failed", e);
        }
    }
}
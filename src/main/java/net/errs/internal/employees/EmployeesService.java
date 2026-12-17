package net.errs.internal.employees;

import java.sql.Connection;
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

    /** 0024: the legacy Employee List name shape (Employee Name
     *  column carries the middle initial — "JESSE A MCLEOD",
     *  employee-list-legacy.png). The two dialects disagree on
     *  CONCAT(NULL, x): MySQL NULL-propagates the whole call, H2
     *  treats the NULL argument as empty — a bare CONCAT with the
     *  middlename inline would blank (MySQL) or double-space (H2)
     *  every row without one, so the middle part sits in a CASE. */
    static final String NAME_EXPR =
            "TRIM(CONCAT(e.first_name, ' ',"
            + " CASE WHEN COALESCE(e.middle_name, '') = '' THEN ''"
            + " ELSE CONCAT(e.middle_name, ' ') END, e.last_name))";

    /** 0024: the legacy "City, State, Zip Code" column ("Albany, Ga
     *  31721"); the separator only appears when a locality part is
     *  present, so an empty row stays empty instead of a lone comma. */
    static final String CSZ_EXPR =
            "TRIM(CONCAT(COALESCE(e.city, ''), CASE"
            + " WHEN COALESCE(e.state, '') = ''"
            + " AND COALESCE(e.zip, '') = '' THEN '' ELSE ', ' END,"
            + " COALESCE(e.state, ''), ' ', COALESCE(e.zip, '')))";

    /** One Employee list grid row. The database key stays a navigation
     *  value (links), never a column (docs: User-visible identifiers).
     *  0024: supervisor/address/CSZ join the row — the legacy Employee
     *  List columns; SSN and birth date stay off the grid (form-only
     *  parity, PII note in FX-EMPLOYEE.md). */
    public record EmployeeGridRow(long id, String code, String name,
                                  String supervisor, String address,
                                  String csz, String phone,
                                  String hireDate, boolean active) {}

    /** Grid columns for the Employee list: also the SQL whitelist used
     *  for sorting and filters. Legacy order (employee-list-legacy.png:
     *  Employee ID, Employee Name, Supervisor, Address, City/State/Zip)
     *  first, then the ERRS-native phone/hire-date/active columns. */
    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("code", "Code", "text",
                        "COALESCE(e.employee_code, '')"),
                new ListGrid.Column("name", "Name", "text", NAME_EXPR),
                new ListGrid.Column("supervisor", "Supervisor", "text",
                        "COALESCE(e.supervisor, '')"),
                new ListGrid.Column("address", "Address", "text",
                        "COALESCE(e.address_line1, '')"),
                new ListGrid.Column("csz", "City, State, Zip", "text",
                        CSZ_EXPR),
                new ListGrid.Column("phone", "Phone", "text",
                        "COALESCE(e.phone, '')"),
                new ListGrid.Column("hireDate", "Hire Date", "date",
                        "e.hire_date"),
                new ListGrid.Column("active", "Active", "text",
                        "CASE WHEN e.active THEN 'Y' ELSE 'N' END"));
    }

    /** Paged employee list: COUNT and rows share ONE predicate, sorting
     *  applies before LIMIT, employee_id is the unique tie breaker.
     *  The status filter maps the legacy active-employee view; "all"
     *  widens it, "inactive" narrows it. Nulls stay null (hire date is
     *  optional) — never read as zero. */
    public ListGrid.Page<EmployeeGridRow> gridPage(int page, int size,
                                                   Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = listColumns();
        var sort = ListGrid.sort(form, columns, "name");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "e.employee_id");
        String status = form.get("status") == null ? "active"
                : form.get("status").trim();
        String scope = switch (status) {
            case "all" -> "1 = 1";
            case "inactive" -> "e.active = FALSE";
            default -> "e.active = TRUE";
        };
        String like = "%" + (form.get("q") == null ? "" : form.get("q").trim()) + "%";
        String predicate = " WHERE " + scope
                + " AND (COALESCE(e.employee_code, '') LIKE ?"
                + " OR " + NAME_EXPR + " LIKE ?"
                + " OR COALESCE(e.phone, '') LIKE ?)" + filters.sql();
        List<Object> args = new ArrayList<>(List.of(like, like, like));
        args.addAll(filters.args());
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM employees e" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<EmployeeGridRow> rows = EngineDb.queryList(conn,
                    "SELECT e.employee_id, COALESCE(e.employee_code, ''),"
                    + " " + NAME_EXPR + ","
                    + " COALESCE(e.supervisor, ''), COALESCE(e.address_line1, ''),"
                    + " " + CSZ_EXPR + ","
                    + " COALESCE(e.phone, ''), COALESCE(CONCAT('', e.hire_date), ''),"
                    + " e.active FROM employees e" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new EmployeeGridRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7),
                            rs.getString(8), rs.getBoolean(9)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Employee detail with time entries and appointments. */
    public Map<String, Object> detail(long employeeId) {
        return engines.engine().readTx(conn -> {
            // 0024: the frmEmployees detail-form parity fields join
            // the head row (the pay-type combo resolves through the
            // tblPRPayType -> pay_types import; an unmapped id stays
            // null). SSN/birth date ride here and on the edit form —
            // legacy form parity, never on the list grid (PII).
            Map<String, Object> head = EngineDb.querySingle(conn,
                    "SELECT e.employee_id, e.employee_code, e.first_name,"
                    + " e.last_name, e.email, e.phone, e.hire_date,"
                    + " e.termination_date, e.active, e.middle_name,"
                    + " e.supervisor, e.address_line1, e.address_line2,"
                    + " e.city, e.state, e.zip, e.home_phone, e.ssn,"
                    + " e.birth_date, e.last_review, e.next_review,"
                    + " e.emerg_notify, e.current_status, e.comments,"
                    + " e.sex_male, e.pay, e.pay_type_id, pt.pay_desc"
                    + " FROM employees e LEFT JOIN pay_types pt"
                    + " ON pt.pay_type_id = e.pay_type_id"
                    + " WHERE e.employee_id = ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("code", rs.getString(2));
                        m.put("firstName", rs.getString(3));
                        m.put("lastName", rs.getString(4));
                        m.put("name", trim(rs.getString(3)) + " "
                                + trim(rs.getString(4)));
                        m.put("email", rs.getString(5));
                        m.put("phone", rs.getString(6));
                        m.put("hireDate", rs.getString(7));
                        m.put("terminationDate", rs.getString(8));
                        m.put("active", rs.getBoolean(9));
                        m.put("middleName", rs.getString(10));
                        m.put("supervisor", rs.getString(11));
                        m.put("addressLine1", rs.getString(12));
                        m.put("addressLine2", rs.getString(13));
                        m.put("city", rs.getString(14));
                        m.put("state", rs.getString(15));
                        m.put("zip", rs.getString(16));
                        m.put("homePhone", rs.getString(17));
                        m.put("ssn", rs.getString(18));
                        m.put("birthDate", rs.getString(19));
                        m.put("lastReview", rs.getString(20));
                        m.put("nextReview", rs.getString(21));
                        m.put("emergNotify", rs.getString(22));
                        m.put("currentStatus", rs.getString(23));
                        m.put("comments", rs.getString(24));
                        m.put("sexMale", rs.getObject(25) == null
                                ? null : rs.getBoolean(25));
                        m.put("pay", rs.getBigDecimal(26));
                        m.put("payTypeId", rs.getObject(27) == null
                                ? null : rs.getLong(27));
                        m.put("payDesc", rs.getString(28));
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
    /** Legacy frmEmpClockInOut (tblEmpTimeClock Clockin/ClockOut
     *  pairs): start a punch session or close the open one. The
     *  WO-context variant (frmEmpClockInOutWO) carries an optional
     *  work order id. The session row uses entry_kind 'shift'
     *  (ck_time_entry_kind allows labor/shift/break/other): clock
     *  in sets started_at with ended_at NULL, clock out stamps
     *  ended_at (ck_time_entry_order guarantees ended >= started). */
    public void punch(long employeeId, String kind, Long workOrderId) {
        try (Connection conn = ds.getConnection()) {
            // QA-6/F7-family: references validated at the edge — a
            // nonexistent employee or work order used to surface as
            // the raw FK violation -> Invariant 500.
            requireRef(conn, "employees", "employee_id", employeeId,
                    "employee");
            if ("out".equals(kind)) {
                Long open = EngineDb.querySingle(conn,
                        "SELECT time_entry_id FROM time_entries"
                        + " WHERE employee_id = ? AND ended_at IS NULL"
                        + " AND entry_kind = 'shift'"
                        + " ORDER BY started_at DESC LIMIT 1",
                        rs -> rs.getLong(1), employeeId);
                if (open == null) {
                    throw new ErrsException.Validation(
                            "no open punch to close");
                }
                EngineDb.exec(conn,
                        "UPDATE time_entries SET ended_at = NOW(6)"
                        + " WHERE time_entry_id = ?", open);
            } else {
                if (workOrderId != null) {
                    requireRef(conn, "work_orders", "work_order_id",
                            workOrderId, "work order");
                }
                EngineDb.exec(conn,
                        "INSERT INTO time_entries (employee_id,"
                        + " work_order_id, entry_kind, started_at)"
                        + " VALUES (?, ?, 'shift', NOW(6))",
                        employeeId, workOrderId);
            }
        } catch (SQLException e) {
            throw new ErrsException.Invariant("punch failed", e);
        }
    }

    /** Legacy frmEmpEditPunch: edit a punch row's notes
     *  (time_entries.notes); employee-owned rows only. */
    public void updatePunchNotes(long employeeId, long entryId,
                                 String notes) {
        try (Connection conn = ds.getConnection()) {
            EngineDb.exec(conn,
                    "UPDATE time_entries SET notes = ?"
                    + " WHERE time_entry_id = ? AND employee_id = ?",
                    notes == null || notes.isBlank()
                            ? null : notes.trim(),
                    entryId, employeeId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("punch edit failed", e);
        }
    }

    public long saveEmployee(Map<String, String> form) {
        String code = form.get("code");
        String first = form.get("firstName");
        String last = form.get("lastName");
        if (first == null || first.isBlank()
                || last == null || last.isBlank()) {
            throw new ErrsException.Validation(
                    "first and last name required");
        }
        // QA-6/F9: dates validated + normalized at the edge — raw
        // garbage used to fall through to MySQL 1292 / H2 conversion
        // errors as Invariant 500.
        String hireDate = normalizedDate(form.get("hireDate"), "hireDate");
        String terminationDate = normalizedDate(
                form.get("terminationDate"), "terminationDate");
        // 0024: the frmEmployees parity fields. Widths mirror the
        // legacy column widths (the 0024 header); an over-wide paste
        // is a 400 at the edge, never a MySQL 1406 as Invariant 500.
        String middleName = width(form.get("middleName"), 20,
                "middle name");
        String supervisor = width(form.get("supervisor"), 100,
                "supervisor");
        String addressLine1 = width(form.get("addressLine1"), 80,
                "address");
        String addressLine2 = width(form.get("addressLine2"), 80,
                "address line 2");
        String city = width(form.get("city"), 50, "city");
        String state = width(form.get("state"), 10, "state");
        String zip = width(form.get("zip"), 20, "zip");
        String homePhone = width(form.get("homePhone"), 40,
                "home phone");
        String ssn = width(form.get("ssn"), 18, "SSN");
        String birthDate = normalizedDate(form.get("birthDate"),
                "birthDate");
        String lastReview = normalizedDate(form.get("lastReview"),
                "lastReview");
        String nextReview = normalizedDate(form.get("nextReview"),
                "nextReview");
        String emergNotify = width(form.get("emergNotify"), 200,
                "emergency notify");
        String currentStatus = width(form.get("currentStatus"), 16,
                "current status");
        String comments = form.get("comments");
        Boolean sexMale = switch (form.get("sexMale") == null
                ? "" : form.get("sexMale").trim()) {
            case "true" -> Boolean.TRUE;
            case "false" -> Boolean.FALSE;
            default -> null;
        };
        java.math.BigDecimal pay = Boundary.moneyOrNull(
                form.get("pay"), "pay");
        Long payTypeId = Boundary.idOrNull(form.get("payTypeId"),
                "payTypeId");
        Long id = form.get("employeeId") == null
                || form.get("employeeId").isBlank()
                ? null : Boundary.id(form.get("employeeId"),
                        "employeeId");
        try (Connection conn = ds.getConnection()) {
            if (payTypeId != null) {
                requireRef(conn, "pay_types", "pay_type_id", payTypeId,
                        "pay type");
            }
            if (id == null) {
                return EngineDb.insertReturnKey(conn,
                        "INSERT INTO employees (employee_code,"
                        + " first_name, last_name, email, phone,"
                        + " hire_date, termination_date, active,"
                        + " middle_name, supervisor, address_line1,"
                        + " address_line2, city, state, zip,"
                        + " home_phone, ssn, birth_date, last_review,"
                        + " next_review, emerg_notify, current_status,"
                        + " comments, sex_male, pay, pay_type_id)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                        + " ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        code, first, last, form.get("email"),
                        form.get("phone"), hireDate, terminationDate,
                        Boolean.parseBoolean(
                                form.getOrDefault("active", "true")),
                        middleName, supervisor, addressLine1,
                        addressLine2, city, state, zip, homePhone, ssn,
                        birthDate, lastReview, nextReview, emergNotify,
                        currentStatus, comments, sexMale, pay,
                        payTypeId);
            }
            EngineDb.exec(conn,
                    "UPDATE employees SET employee_code = ?,"
                    + " first_name = ?, last_name = ?, email = ?,"
                    + " phone = ?, hire_date = ?, termination_date = ?,"
                    + " active = ?, middle_name = ?, supervisor = ?,"
                    + " address_line1 = ?, address_line2 = ?, city = ?,"
                    + " state = ?, zip = ?, home_phone = ?, ssn = ?,"
                    + " birth_date = ?, last_review = ?, next_review = ?,"
                    + " emerg_notify = ?, current_status = ?,"
                    + " comments = ?, sex_male = ?, pay = ?,"
                    + " pay_type_id = ? WHERE employee_id = ?",
                    code, first, last, form.get("email"),
                    form.get("phone"), hireDate, terminationDate,
                    Boolean.parseBoolean(
                            form.getOrDefault("active", "true")),
                    middleName, supervisor, addressLine1,
                    addressLine2, city, state, zip, homePhone, ssn,
                    birthDate, lastReview, nextReview, emergNotify,
                    currentStatus, comments, sexMale, pay, payTypeId,
                    id);
            return id;
        } catch (SQLException e) {
            if (net.errs.internal.support.SqlErrors.isDuplicate(e)) {
                throw new ErrsException.Duplicate(
                        "employee code already exists: " + code);
            }
            throw new ErrsException.Invariant("employee save failed", e);
        }
    }

    /** Pay-type combo source for the employee form (legacy
     *  ~sq_cfrmEmployees~sq_ccboPayTypeID: tblPRPayType.PayDesc
     *  ORDER BY PayDesc; the import carries the master — 0024). */
    public List<Map<String, Object>> payTypeOptions() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT pay_type_id, pay_desc FROM pay_types"
                + " WHERE shop_id = ? ORDER BY pay_desc",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("desc", rs.getString(2));
                    return m;
                }, engines.engine().config().shopId()));
    }

    /** QA-6/F9 family: edge-validate an optional text field against
     *  its legacy column width; null when absent. */
    private static String width(Object v, int max, String field) {
        String s = Boundary.text(v);
        if (s != null && s.length() > max) {
            throw new ErrsException.Validation(
                    field + " is too long (" + max + ")");
        }
        return s;
    }

    /** Create appointment. */
    public long createAppointment(Map<String, String> form) {
        Long employeeId = Boundary.idOrNull(
                form.get("employeeId"), "employeeId");
        long customerId = Boundary.id(form.get("customerId"),
                "customerId");
        java.time.LocalDateTime startsAt = Boundary.requiredDateTime(
                form.get("startsAt"), "startsAt");
        Long assetId = Boundary.idOrNull(form.get("assetId"), "assetId");
        try (Connection conn = ds.getConnection()) {
            // QA-6/F7-family: references validated at the edge — a
            // well-formed but nonexistent customer/employee/asset
            // used to surface as the FK violation -> Invariant 500.
            requireRef(conn, "customers", "customer_id", customerId,
                    "customer");
            if (employeeId != null) {
                requireRef(conn, "employees", "employee_id", employeeId,
                        "employee");
            }
            if (assetId != null) {
                requireRef(conn, "assets", "asset_id", assetId, "asset");
            }
            return EngineDb.insertReturnKey(conn,
                    "INSERT INTO appointments (shop_id, customer_id,"
                    + " asset_id, assigned_employee_id, starts_at,"
                    + " expected_minutes, status, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, 'scheduled', ?)",
                    engines.engine().config().shopId(), customerId,
                    assetId,
                    employeeId,
                    java.sql.Timestamp.valueOf(startsAt),
                    Boundary.idOrNull(form.get("minutes"),
                            "minutes") == null
                            ? null
                            : Math.toIntExact(Boundary.id(
                                    form.get("minutes"), "minutes")),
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
                    + " WHERE appointment_id = ? AND shop_id = ?",
                    appointmentId, engines.engine().config().shopId());
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "appointment cancel failed", e);
        }
    }

    /**
     * One appointment for the edit form (legacy frmAppointmentEdit),
     * shop-scoped; throws Validation when unknown.
     */
    public Map<String, Object> getAppointment(long appointmentId) {
        return engines.engine().readTx(conn -> {
            Map<String, Object> m = EngineDb.querySingle(conn,
                    "SELECT a.appointment_id, a.customer_id, a.asset_id,"
                    + " a.assigned_employee_id, a.starts_at,"
                    + " a.expected_minutes, a.status, COALESCE(a.notes, '')"
                    + " FROM appointments a"
                    + " WHERE a.appointment_id = ? AND a.shop_id = ?",
                    rs -> {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", rs.getLong(1));
                        row.put("customerId",
                                rs.getObject(2) == null ? null
                                        : rs.getLong(2));
                        row.put("assetId", rs.getObject(3) == null ? null
                                : rs.getLong(3));
                        row.put("employeeId",
                                rs.getObject(4) == null ? null
                                        : rs.getLong(4));
                        row.put("startsAt", rs.getTimestamp(5));
                        row.put("startsAtLocal",
                                rs.getTimestamp(5) == null ? null
                                        : rs.getTimestamp(5)
                                                .toLocalDateTime());
                        row.put("minutes", rs.getObject(6) == null ? null
                                : rs.getInt(6));
                        row.put("status", rs.getString(7));
                        row.put("notes", rs.getString(8));
                        return row;
                    },
                    appointmentId, engines.engine().config().shopId());
            if (m == null) {
                throw new ErrsException.Validation(
                        "unknown appointment id " + appointmentId);
            }
            return m;
        });
    }

    /**
     * Update appointment (legacy frmAppointmentEdit field edits +
     * frmAppointmentsDateChange reschedule: ApDate/ApTime ->
     * starts_at). Shop-scoped; only scheduled rows are editable
     * (legacy edits act on open appointments).
     */
    public void updateAppointment(long appointmentId,
                                  Map<String, String> form) {
        Long customerId = Boundary.idOrNull(form.get("customerId"),
                "customerId");
        if (customerId == null) {
            throw new ErrsException.Validation("customer required");
        }
        if (form.get("startsAt") == null || form.get("startsAt").isBlank()) {
            throw new ErrsException.Validation("start date required");
        }
        java.time.LocalDateTime startsAt = Boundary.dateTime(
                form.get("startsAt"), "startsAt");
        Long employeeId = Boundary.idOrNull(form.get("employeeId"),
                "employeeId");
        Long assetId = Boundary.idOrNull(form.get("assetId"), "assetId");
        try (Connection conn = ds.getConnection()) {
            // QA-6/F7-family: references validated at the edge (same
            // convention as createAppointment).
            requireRef(conn, "customers", "customer_id", customerId,
                    "customer");
            if (employeeId != null) {
                requireRef(conn, "employees", "employee_id", employeeId,
                        "employee");
            }
            if (assetId != null) {
                requireRef(conn, "assets", "asset_id", assetId, "asset");
            }
            Long existing = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM appointments"
                    + " WHERE appointment_id = ? AND shop_id = ?"
                    + " AND status = 'scheduled'",
                    rs -> rs.getLong(1), appointmentId,
                    engines.engine().config().shopId());
            if (existing == null || existing == 0) {
                throw new ErrsException.Validation(
                        "unknown or non-scheduled appointment "
                        + appointmentId);
            }
            EngineDb.exec(conn,
                    "UPDATE appointments SET customer_id = ?,"
                    + " asset_id = ?, assigned_employee_id = ?,"
                    + " starts_at = ?, expected_minutes = ?,"
                    + " notes = ? WHERE appointment_id = ? AND shop_id = ?",
                    customerId,
                    assetId,
                    employeeId,
                    java.sql.Timestamp.valueOf(startsAt),
                    Boundary.idOrNull(form.get("minutes"),
                            "minutes") == null
                            ? null
                            : Math.toIntExact(Boundary.id(
                                    form.get("minutes"), "minutes")),
                    form.get("notes"), appointmentId,
                    engines.engine().config().shopId());
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "appointment update failed", e);
        }
    }

    /**
     * Shop-scoped appointment list (customer + employee names).
     * Optional employee filter + appointment-date filter implement the
     * legacy frmAppEmpSch employee schedule view (qryAppointmentEmpSch:
     * Appointment Date + Employee filters, TechTime column).
     */
    public List<Map<String, Object>> listAppointments(String q,
                                                      Long employeeId,
                                                      String apDate,
                                                      int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        long ef = employeeId == null ? 0L : employeeId;
        String ds = apDate == null ? "" : apDate.trim();
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT a.appointment_id, a.starts_at,"
                + " a.expected_minutes, a.status,"
                + " COALESCE(a.notes, ''),"
                + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                + " COALESCE(c.first_name, ''), ' ',"
                + " COALESCE(c.last_name, ''))) AS customer,"
                + " TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
                + " COALESCE(e.last_name, ''))) AS employee,"
                + " TRIM(CONCAT(COALESCE(CONCAT('', v.model_year), ''), ' ',"
                + " COALESCE(v.manufacturer, ''), ' ',"
                + " COALESCE(v.model, ''))) AS vehicle"
                + " FROM appointments a"
                + " JOIN customers c ON c.customer_id = a.customer_id"
                + " LEFT JOIN employees e"
                + " ON e.employee_id = a.assigned_employee_id"
                + " LEFT JOIN assets v ON v.asset_id = a.asset_id"
                + " WHERE a.shop_id = ?"
                + " AND (? = 0 OR a.assigned_employee_id = ?)"
                + " AND (? = '' OR DATE(a.starts_at) = ?)"
                + " AND (? = '' OR c.company_name LIKE ?"
                + " OR c.first_name LIKE ? OR c.last_name LIKE ?)"
                + " ORDER BY a.starts_at DESC LIMIT ?",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("startsAt", rs.getString(2));
                    m.put("minutes", rs.getInt(3));
                    m.put("status", rs.getString(4));
                    m.put("notes", rs.getString(5));
                    m.put("customer", rs.getString(6));
                    m.put("employee", rs.getString(7));
                    m.put("vehicle", rs.getString(8));
                    return m;
                }, engines.engine().config().shopId(),
                ef, ef, ds, ds,
                like, like, like, like, limit));
    }

    /** Grid row for the Appointments list. Null expected minutes stay
     *  null (never silently zero); the appointment id is the row key
     *  for the Edit/Cancel actions, never a column. */
    public record AppointmentRow(long id, String startsAt,
                                 Integer minutes, String status,
                                 String notes, String customer,
                                 String employee, String vehicle) {}

    /** Grid columns for the Appointments list: customer/employee/vehicle
     *  names, the start datetime, expected minutes and status. */
    public static List<ListGrid.Column> appointmentColumns() {
        return List.of(
                new ListGrid.Column("customer", "Customer", "text",
                        "TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                        + " COALESCE(c.first_name, ''), ' ',"
                        + " COALESCE(c.last_name, '')))"),
                new ListGrid.Column("employee", "Employee", "text",
                        "TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
                        + " COALESCE(e.last_name, '')))"),
                new ListGrid.Column("vehicle", "Vehicle", "text",
                        "TRIM(CONCAT(COALESCE(CONCAT('', v.model_year),"
                        + " ''), ' ',"
                        + " COALESCE(v.manufacturer, ''), ' ',"
                        + " COALESCE(v.model, '')))"),
                new ListGrid.Column("startsAt", "Starts", "date",
                        "a.starts_at"),
                new ListGrid.Column("minutes", "Min", "number",
                        "a.expected_minutes"),
                new ListGrid.Column("status", "Status", "text",
                        "a.status"),
                new ListGrid.Column("notes", "Notes", "text",
                        "COALESCE(a.notes, '')"));
    }

    /** Paged appointment list: COUNT and rows share ONE predicate
     *  (legacy frmAppEmpSch employee + appointment-date filters plus
     *  the customer search), sorting applies before LIMIT and
     *  appointment_id is the unique tie breaker. */
    public ListGrid.Page<AppointmentRow> appointmentPage(int page,
                                                         int size,
                                                         Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = appointmentColumns();
        var sort = ListGrid.sort(form, columns, "startsAt");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "a.appointment_id");
        String q = form.get("q") == null ? "" : form.get("q").trim();
        // QA-6/F8: filter values validated at the edge. The raw strings
        // used to bind against the BIGINT/DATE slots directly — MySQL
        // coerced garbage silently (empty result), H2 threw a conversion
        // error (Invariant 500). One contract on both profiles: 400.
        String employeeIdRaw = form.get("employeeId") == null ? ""
                : form.get("employeeId").trim();
        Long employeeFilter = employeeIdRaw.isEmpty() ? null
                : Boundary.id(employeeIdRaw, "employeeId");
        String apDateRaw = form.get("apDate") == null ? ""
                : form.get("apDate").trim();
        java.time.LocalDate apDate = apDateRaw.isEmpty() ? null
                : Boundary.date(apDateRaw, "apDate");
        String like = "%" + q + "%";
        String predicate = " FROM appointments a"
                + " JOIN customers c ON c.customer_id = a.customer_id"
                + " LEFT JOIN employees e"
                + " ON e.employee_id = a.assigned_employee_id"
                + " LEFT JOIN assets v ON v.asset_id = a.asset_id"
                + " WHERE a.shop_id = ?"
                + " AND (? = '' OR a.assigned_employee_id = ?)"
                + " AND (? = '' OR DATE(a.starts_at) = ?)"
                + " AND (? = '' OR c.company_name LIKE ?"
                + " OR c.first_name LIKE ? OR c.last_name LIKE ?)"
                + filters.sql();
        List<Object> args = new ArrayList<>();
        args.add(engines.engine().config().shopId());
        args.add(employeeIdRaw);
        args.add(employeeFilter == null ? "" : employeeFilter);
        args.add(apDateRaw);
        args.add(apDate == null ? "" : java.sql.Date.valueOf(apDate));
        java.util.Collections.nCopies(4, like).forEach(args::add);
        args.addAll(filters.args());
        return engines.engine().readTx(conn -> {
            Long n = EngineDb.querySingle(conn, "SELECT COUNT(*)"
                    + predicate, rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<AppointmentRow> rows = EngineDb.queryList(conn,
                    "SELECT a.appointment_id, a.starts_at,"
                    + " a.expected_minutes, a.status,"
                    + " COALESCE(a.notes, ''),"
                    + " TRIM(CONCAT(COALESCE(c.company_name, ''), ' ',"
                    + " COALESCE(c.first_name, ''), ' ',"
                    + " COALESCE(c.last_name, ''))) AS customer,"
                    + " TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
                    + " COALESCE(e.last_name, ''))) AS employee,"
                    + " TRIM(CONCAT(COALESCE(CONCAT('', v.model_year),"
                    + " ''), ' ',"
                    + " COALESCE(v.manufacturer, ''), ' ',"
                    + " COALESCE(v.model, ''))) AS vehicle" + predicate
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    rs -> new AppointmentRow(rs.getLong(1),
                            rs.getString(2),
                            rs.getObject(3, Integer.class),
                            rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7),
                            rs.getString(8)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Customer picker source (same contract as the WO wizard). */
    public List<Map<String, Object>> customerSearch(String q, int limit) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection conn = ds.getConnection()) {
            return EngineDb.queryList(conn,
                    "SELECT customer_id, COALESCE(company_name, ''),"
                    + " COALESCE(first_name, ''), COALESCE(last_name, ''),"
                    + " COALESCE((SELECT phone FROM customer_contacts"
                    + " WHERE customer_id = c.customer_id"
                    + " AND is_primary = TRUE LIMIT 1), '') FROM customers c"
                    + " WHERE c.deleted_at IS NULL AND"
                    + " (c.company_name LIKE ? OR c.last_name LIKE ?"
                    + " OR c.first_name LIKE ?) ORDER BY c.customer_id DESC"
                    + " LIMIT ?",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("company", rs.getString(2));
                        m.put("first", rs.getString(3));
                        m.put("last", rs.getString(4));
                        m.put("phone", rs.getString(5));
                        return m;
                    }, like, like, like, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer search failed", e);
        }
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** QA-6/F9: edge-validate an optional date; returns the normalized
     *  YYYY-MM-DD string (null when blank). Garbage rejects as 400
     *  instead of falling through to a SQL conversion error (500). */
    private static String normalizedDate(Object v, String field) {
        String s = Boundary.text(v);
        return s == null || s.isBlank() ? null
                : Boundary.date(s, field).toString();
    }

    /** QA-6/F7-family: edge-validate an FK reference before write —
     *  mirrors the WorkOrderService/EstimateService requireRef
     *  convention. Existence only; soft-deleted rows keep their
     *  current behavior. */
    private static void requireRef(java.sql.Connection conn, String table,
            String pk, long id, String label) throws java.sql.SQLException {
        Long n = EngineDb.querySingle(conn,
                "SELECT COUNT(*) FROM " + table + " WHERE " + pk + " = ?",
                rs -> rs.getLong(1), id);
        if (n == null || n == 0) {
            throw new ErrsException.Validation(label + " not found");
        }
    }
}
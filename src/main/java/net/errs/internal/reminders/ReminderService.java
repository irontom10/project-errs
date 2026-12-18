package net.errs.internal.reminders;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Reminders module — legacy "reminders" feature (kb/11 menu paths
 * "Work Orders/Estimates -> reminders" and "Reports/Marketing ->
 * reminders"; forms frmCR*, frmInternalReminders).
 *
 * <p>Data home: legacy tblReminders -> {@code maintenance_plans} (types with
 * default day/mile intervals), tblRemindersSet -> {@code maintenance_reminders}
 * (per customer/vehicle instances; legacy Sent flag -> status active/done),
 * tblInternalReminders -> {@code internal_reminders} (employee notes).
 * Migration 003 adds shop scoping; tools/import_reminders.py lands the HIST
 * rows (shop 363) with external_record_links traceability.
 *
 * <p>Legacy semantics reproduced: marking a reminder "sent" sets the legacy
 * Sent flag — here status='done' plus last_notified_at (the schema's
 * notification timestamp). No money is ever computed here.
 */
@Service
public class ReminderService {

    /** One page of a list query. */
    public record Page<T>(List<T> items, long total, int page, int size) {
        public int pages() {
            return size <= 0 ? 0 : (int) ((total + size - 1) / size);
        }
    }

    public record PlanRow(long planId, String name, Integer intervalDays,
                          Long intervalMiles, Boolean intervalHours,
                          boolean active, long dueCount) {}

    public record ReminderRow(long reminderId, long planId, String planName,
                              String customerName, String assetLabel,
                              LocalDate lastServiceAt, LocalDate nextDueOn,
                              Long nextDueMileage, String status,
                              Timestamp lastNotifiedAt) {}

    public record InternalRow(long id, String empId, String notes,
                              Timestamp irDate, Timestamp irTime) {}

    private final javax.sql.DataSource dataSource;
    private final long shopId;
    private final EngineDb db;

    public ReminderService(javax.sql.DataSource dataSource, ShopContext shop) {
        this.dataSource = dataSource;
        this.shopId = shop.shopId();
        this.db = new EngineDb(dataSource);
    }

    /** Reminder types (legacy tblReminders) with due-instance counts. */
    public List<PlanRow> plans() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT mp.maintenance_plan_id, mp.name, mp.interval_days,"
                + " mp.interval_miles, mp.interval_hours, mp.active,"
                + " (SELECT COUNT(*) FROM maintenance_reminders mr"
                + "  WHERE mr.maintenance_plan_id = mp.maintenance_plan_id"
                + "  AND mr.status = 'active') FROM maintenance_plans mp"
                + " WHERE mp.shop_id = ? ORDER BY mp.name",
                rs -> new PlanRow(rs.getLong(1), rs.getString(2),
                        rs.getObject(3) == null ? null
                                : ((Number) rs.getObject(3)).intValue(),
                        rs.getObject(4) == null ? null : rs.getLong(4),
                        rs.getObject(5) == null ? null : rs.getBoolean(5),
                        rs.getBoolean(6), rs.getLong(7)),
                shopId));
    }

    /** Due instances (legacy tblRemindersSet), shop-scoped. */
    public Page<ReminderRow> reminders(String status, int page, int size) {
        String st = status == null ? "" : status.trim();
        int p = Math.max(1, page);
        int s = Math.min(500, Math.max(1, size));
        String where = "WHERE mr.shop_id = ?"
                + " AND (? = '' OR mr.status = ?)";
        return db.inTx(conn -> {
            Long total = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM maintenance_reminders mr " + where,
                    rs -> rs.getLong(1), shopId, st, st);
            return new Page<>(EngineDb.queryList(conn,
                    ROW_SELECT
                    + where
                    + " ORDER BY mr.next_due_on IS NULL, mr.next_due_on,"
                    + " mr.reminder_id LIMIT ? OFFSET ?",
                    ReminderService::mapRow,
                    shopId, st, st, s, (p - 1) * s),
                    total, p, s);
        });
    }

    /** Trusted grid expressions (never built from HTTP input). */
    private static final String CUSTOMER_EXPR =
            "COALESCE(NULLIF(c.company_name, ''),"
            + " CONCAT_WS(' ', c.first_name, c.last_name), '')";
    private static final String VEHICLE_EXPR =
            "CONCAT_WS(' ', a.model_year, a.manufacturer, a.model,"
            + " a.unit_number)";

    private static final String ROW_SELECT =
            "SELECT mr.reminder_id, mr.maintenance_plan_id,"
            + " mp.name, " + CUSTOMER_EXPR + ","
            + " " + VEHICLE_EXPR + ", mr.last_service_at, mr.next_due_on,"
            + " mr.next_due_mileage, mr.status, mr.last_notified_at"
            + " FROM maintenance_reminders mr"
            + " JOIN maintenance_plans mp"
            + "  ON mp.maintenance_plan_id = mr.maintenance_plan_id"
            + " LEFT JOIN customers c ON c.customer_id = mr.customer_id"
            + " LEFT JOIN assets a ON a.asset_id = mr.asset_id ";

    /** Shared list grid columns for the due-reminders list. The
     *  primary key stays a tie breaker and routing value only. */
    public static List<ListGrid.Column> reminderColumns() {
        return List.of(
                new ListGrid.Column("reminder", "Reminder", "text", "mp.name"),
                new ListGrid.Column("customer", "Customer", "text", CUSTOMER_EXPR),
                new ListGrid.Column("vehicle", "Vehicle", "text", VEHICLE_EXPR),
                new ListGrid.Column("lastService", "Last Service", "date",
                        "mr.last_service_at"),
                new ListGrid.Column("due", "Due", "date", "mr.next_due_on"),
                new ListGrid.Column("dueMileage", "Due Miles", "number",
                        "mr.next_due_mileage"),
                new ListGrid.Column("status", "Status", "text", "mr.status"));
    }

    /** One page of due reminders. The legacy status dropdown and the
     *  shared column filters feed ONE predicate used by both the
     *  count and the row query; sorting applies before LIMIT with
     *  the reminder id as the unique tie breaker. */
    public ListGrid.Page<ReminderRow> gridPage(String status, int page,
                                               int size,
                                               Map<String, String> form) {
        String st = status == null ? "" : status.trim();
        if (!List.of("", "active", "done").contains(st)) {
            throw new ErrsException.Validation(
                    "unknown reminder status: " + status);
        }
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = reminderColumns();
        var sort = ListGrid.sort(form, columns, "due");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "mr.reminder_id");
        String predicate = " WHERE mr.shop_id = ?"
                + " AND (? = '' OR mr.status = ?)" + filters.sql();
        List<Object> args = new ArrayList<>(List.of(shopId, st, st));
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM maintenance_reminders mr"
                    + " JOIN maintenance_plans mp"
                    + "  ON mp.maintenance_plan_id = mr.maintenance_plan_id"
                    + " LEFT JOIN customers c ON c.customer_id = mr.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = mr.asset_id"
                    + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    ROW_SELECT + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    ReminderService::mapRow, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    private static ReminderRow mapRow(java.sql.ResultSet rs)
            throws java.sql.SQLException {
        return new ReminderRow(rs.getLong(1), rs.getLong(2),
                rs.getString(3), rs.getString(4),
                rs.getString(5),
                rs.getDate(6) == null ? null : rs.getDate(6).toLocalDate(),
                rs.getDate(7) == null ? null : rs.getDate(7).toLocalDate(),
                rs.getObject(8) == null ? null : rs.getLong(8),
                rs.getString(9), rs.getTimestamp(10));
    }

    /** One instance (legacy frmCRViewSub detail view), shop-scoped. */
    public ReminderRow get(long reminderId) {
        return db.inTx(conn -> EngineDb.querySingle(conn,
                ROW_SELECT + "WHERE mr.shop_id = ? AND mr.reminder_id = ?",
                ReminderService::mapRow, shopId, reminderId));
    }

    /** Legacy "Customer Reminders List" (corpus 12411: tblRemindersSet
     *  WHERE CustomerID = frmWODetail AND VehicleID = txtVehicleID,
     *  Sent = 0) scoped to one WO's customer and vehicle, plus the
     *  legacy Due Between filter (frmCRCreate txtDueFrom/txtDueTo ->
     *  DateDue BETWEEN, corpus 81837). A null asset widens to the
     *  customer's whole reminder set (legacy equality match on a
     *  missing vehicle id matches nothing, but the WO-scoped list
     *  would then be empty by construction; the customer set is the
     *  honest fallback and is documented on the page). */
    public List<ReminderRow> byCustomerAndAsset(long customerId,
            Long assetId, java.time.LocalDate dueFrom,
            java.time.LocalDate dueTo) {
        StringBuilder sql = new StringBuilder(ROW_SELECT)
                .append(" WHERE mr.shop_id = ? AND mr.customer_id = ?")
                .append(" AND mr.status = 'active'");
        List<Object> args = new ArrayList<>();
        args.add(shopId);
        args.add(customerId);
        if (assetId != null) {
            sql.append(" AND mr.asset_id = ?");
            args.add(assetId);
        }
        if (dueFrom != null) {
            sql.append(" AND mr.next_due_on >= ?");
            args.add(java.sql.Date.valueOf(dueFrom));
        }
        if (dueTo != null) {
            sql.append(" AND mr.next_due_on <= ?");
            args.add(java.sql.Date.valueOf(dueTo));
        }
        sql.append(" ORDER BY mp.name, mr.next_due_on, mr.reminder_id");
        return db.inTx(conn -> EngineDb.queryList(conn, sql.toString(),
                ReminderService::mapRow, args.toArray()));
    }

    /**
     * Create an instance (legacy frmCRCreate: plan + customer + vehicle
     * + DateFinished/DateDue/Mileage -> tblRemindersSet row). Validates
     * the plan belongs to this shop and the vehicle belongs to the
     * customer (legacy join RemindersSet.CustomerID/VehicleID); status
     * starts 'active' (legacy Sent=0).
     */
    public long create(long planId, Long customerId, Long assetId,
                       LocalDate lastServiceAt, LocalDate nextDueOn,
                       Long nextDueMileage) {
        return db.inTx(conn -> {
            Long plans = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM maintenance_plans"
                    + " WHERE maintenance_plan_id = ? AND shop_id = ?",
                    rs -> rs.getLong(1), planId, shopId);
            if (plans == null || plans == 0) {
                throw new ErrsException.Validation(
                        "unknown maintenance plan " + planId);
            }
            if (assetId == null || assetId == 0) {
                throw new ErrsException.Validation("vehicle required");
            }
            final Long cust = (customerId != null && customerId != 0)
                    ? customerId : null;
            // F7: existence only — soft-deleted vehicles remain valid
            // references (stale forms, API callers).
            Long assets = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM assets WHERE asset_id = ?",
                    rs -> rs.getLong(1), assetId);
            if (assets == null || assets == 0) {
                throw new ErrsException.Validation(
                        "unknown vehicle " + assetId);
            }
            if (cust != null) {
                Long links = EngineDb.querySingle(conn,
                        "SELECT COUNT(*) FROM asset_customer_links"
                        + " WHERE asset_id = ? AND customer_id = ?",
                        rs -> rs.getLong(1), assetId, cust);
                if (links == null || links == 0) {
                    throw new ErrsException.Validation(
                            "vehicle " + assetId
                            + " does not belong to customer " + cust);
                }
            }
            EngineDb.exec(conn,
                    "INSERT INTO maintenance_reminders"
                    + " (maintenance_plan_id, asset_id, customer_id,"
                    + " last_service_at, next_due_on, next_due_mileage,"
                    + " status, shop_id) VALUES (?,?,?,?,?,?, 'active', ?)",
                    planId, assetId, cust, lastServiceAt, nextDueOn,
                    nextDueMileage, shopId);
            Long id = EngineDb.querySingle(conn, "SELECT LAST_INSERT_ID();",
                    rs -> rs.getLong(1));
            return id == null ? 0L : id;
        });
    }

    /** Legacy "Sent" action: status -> done, last_notified_at -> now. */
    public void markSent(long reminderId) {
        db.inTx(conn -> {
            EngineDb.exec(conn,
                    "UPDATE maintenance_reminders SET status = 'done',"
                    + " last_notified_at = NOW(6)"
                    + " WHERE reminder_id = ? AND shop_id = ?"
                    + " AND status <> 'done'",
                    reminderId, shopId);
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM maintenance_reminders"
                    + " WHERE reminder_id = ? AND shop_id = ?",
                    rs -> rs.getLong(1), reminderId, shopId);
            if (n == null || n == 0) {
                throw new ErrsException.NotFound(
                        "unknown reminder id " + reminderId + " for this shop");
            }
            return null;
        });
    }

    /** Employee notes (legacy tblInternalReminders), shop-scoped. */
    public List<InternalRow> internal() {
        return db.inTx(conn -> EngineDb.queryList(conn,
                "SELECT internal_reminder_id, emp_id, notes, ir_date,"
                + " ir_time FROM internal_reminders WHERE shop_id = ?"
                + " ORDER BY internal_reminder_id",
                rs -> new InternalRow(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getTimestamp(4),
                        rs.getTimestamp(5)),
                shopId));
    }

    /** Shared list grid columns for employee notes. The primary key
     *  stays a tie breaker only; HIST rows carry a free-form employee
     *  code (varchar), not a resolved employee reference. */
    public static List<ListGrid.Column> internalColumns() {
        return List.of(
                new ListGrid.Column("employee", "Employee", "text",
                        "COALESCE(ir.emp_id, '')"),
                new ListGrid.Column("notes", "Notes", "text",
                        "COALESCE(ir.notes, '')"),
                new ListGrid.Column("date", "Date", "date", "ir.ir_date"),
                new ListGrid.Column("time", "Time", "text",
                        "COALESCE(CONCAT('', ir.ir_time), '')"));
    }

    private static final String INTERNAL_SELECT =
            "SELECT ir.internal_reminder_id, ir.emp_id, ir.notes,"
            + " ir.ir_date, ir.ir_time FROM internal_reminders ir";

    /** One page of employee notes; count and rows share the shop-scoped
     *  predicate, sorting applies before LIMIT with the note id as the
     *  unique tie breaker. */
    public ListGrid.Page<InternalRow> internalGridPage(int page, int size,
                                                       Map<String, String> form) {
        int limit = ListGrid.size(size);
        List<ListGrid.Column> columns = internalColumns();
        var sort = ListGrid.sort(form, columns, "date");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort,
                "ir.internal_reminder_id");
        String predicate = " WHERE ir.shop_id = ?" + filters.sql();
        List<Object> args = new ArrayList<>(List.of(shopId));
        args.addAll(filters.args());
        return db.inTx(conn -> {
            Long n = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM internal_reminders ir" + predicate,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            var rows = EngineDb.queryList(conn,
                    INTERNAL_SELECT + predicate + " ORDER BY " + order
                    + " LIMIT ? OFFSET ?",
                    rs -> new InternalRow(rs.getLong(1), rs.getString(2),
                            rs.getString(3), rs.getTimestamp(4),
                            rs.getTimestamp(5)),
                    params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        });
    }

    /** Legacy frmCRCreateLabor/frmCRLaborSub ("Custom Labor
     *  Reminders", corpus 12398-12445): the labor-type reminder rule
     *  (tblCRLabor: LaborID/Days/Miles/AtWith/Run) generating the
     *  per-vehicle reminder set (tblRemindersSet). The rule hosts on
     *  the existing plan/reminder tables — the labor code binds
     *  through the plan name, Days/Miles through interval_days/
     *  interval_miles, Run through active — so generation needs no
     *  migration. AtWith has no column yet (migration sketch in
     *  PARITY-CUSTOMER-DIALOGS.md). */
    public record LaborReminderRequest(long laborCodeId, long customerId,
                                       Integer days, Integer miles,
                                       boolean run) {}

    /** Plan lookup by the labor-bound name within this shop (shared
     *  SQL, H2-proven). The shop filter keeps a same-named plan of
     *  another shop from being reused or updated across shops — the
     *  create() plan check enforces shop_id, so an unscoped lookup
     *  would corrupt the foreign row and fail this shop's generation. */
    public static String planNameLookupSql() {
        return "SELECT maintenance_plan_id FROM maintenance_plans"
                + " WHERE name = ? AND shop_id = ?"
                + " ORDER BY maintenance_plan_id LIMIT 1";
    }

    /** Last known odometer of a vehicle (shared SQL, H2-proven);
     *  void and deleted work orders do not count. */
    public static String lastOdometerSql() {
        return "SELECT COALESCE(MAX(odometer_out), 0) FROM work_orders"
                + " WHERE asset_id = ? AND status <> 'void'"
                + " AND deleted_at IS NULL";
    }

    /** "<code> <title>", the plan name binding (name column cap 200). */
    public static String laborPlanName(String code, String title) {
        String name = (code == null ? "" : code.trim()) + " "
                + (title == null ? "" : title.trim());
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    /** Generate labor reminders for every vehicle linked to the
     *  customer: one plan per labor code (reused across runs,
     *  intervals and active refreshed from the form), one instance
     *  per vehicle (legacy tblRemindersSet rows). Returns the
     *  instance count. */
    public int createLaborReminders(LaborReminderRequest req) {
        if (req.days() == null && req.miles() == null) {
            throw new ErrsException.Validation("days or miles required");
        }
        long plan;
        List<Long> assets;
        try (Connection conn = dataSource.getConnection()) {
            String[] codeTitle = EngineDb.querySingle(conn,
                    "SELECT code, title FROM labor_codes"
                    + " WHERE labor_code_id = ?",
                    rs -> new String[] {rs.getString(1), rs.getString(2)},
                    req.laborCodeId());
            if (codeTitle == null) {
                throw new ErrsException.Validation(
                        "unknown labor type " + req.laborCodeId());
            }
            // F7: existence only — soft-deleted customers remain valid
            // references (stale forms, API callers).
            Long cust = EngineDb.querySingle(conn,
                    "SELECT COUNT(*) FROM customers"
                    + " WHERE customer_id = ?",
                    rs -> rs.getLong(1), req.customerId());
            if (cust == null || cust == 0) {
                throw new ErrsException.Validation(
                        "unknown customer " + req.customerId());
            }
            String name = laborPlanName(codeTitle[0], codeTitle[1]);
            Long found = EngineDb.querySingle(conn, planNameLookupSql(),
                    rs -> rs.getLong(1), name, shopId);
            if (found == null) {
                plan = EngineDb.insertReturnKey(conn,
                        "INSERT INTO maintenance_plans (name,"
                        + " interval_days, interval_miles, active,"
                        + " shop_id) VALUES (?,?,?,?,?)",
                        name, req.days(), req.miles(), req.run(), shopId);
            } else {
                plan = found;
                EngineDb.exec(conn,
                        "UPDATE maintenance_plans SET interval_days = ?,"
                        + " interval_miles = ?, active = ?"
                        + " WHERE maintenance_plan_id = ?",
                        req.days(), req.miles(), req.run(), plan);
            }
            assets = EngineDb.queryList(conn,
                    "SELECT l.asset_id FROM asset_customer_links l"
                    + " JOIN assets a ON a.asset_id = l.asset_id"
                    + " WHERE l.customer_id = ? AND a.deleted_at IS NULL"
                    + " ORDER BY l.link_id",
                    rs -> rs.getLong(1), req.customerId());
        } catch (SQLException e) {
            throw new ErrsException.Invariant(
                    "labor reminder generation failed", e);
        }
        LocalDate today = LocalDate.now();
        int made = 0;
        for (long asset : assets) {
            long odo;
            try (Connection conn = dataSource.getConnection()) {
                Long o = EngineDb.querySingle(conn, lastOdometerSql(),
                        rs -> rs.getLong(1), asset);
                odo = o == null ? 0 : o;
            } catch (SQLException e) {
                throw new ErrsException.Invariant(
                        "odometer lookup failed", e);
            }
            create(plan, req.customerId(), asset, today,
                    req.days() == null ? null : today.plusDays(req.days()),
                    req.miles() == null ? null : odo + req.miles());
            made++;
        }
        return made;
    }
}
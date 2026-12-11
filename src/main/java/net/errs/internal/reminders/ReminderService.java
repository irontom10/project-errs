package net.errs.internal.reminders;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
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
                    "SELECT mr.reminder_id, mr.maintenance_plan_id,"
                    + " mp.name, COALESCE(NULLIF(c.company_name, ''),"
                    + " CONCAT_WS(' ', c.first_name, c.last_name), ''),"
                    + " CONCAT_WS(' ', a.model_year, a.manufacturer, a.model,"
                    + " a.unit_number), mr.last_service_at, mr.next_due_on,"
                    + " mr.next_due_mileage, mr.status, mr.last_notified_at"
                    + " FROM maintenance_reminders mr"
                    + " JOIN maintenance_plans mp"
                    + "  ON mp.maintenance_plan_id = mr.maintenance_plan_id"
                    + " LEFT JOIN customers c ON c.customer_id = mr.customer_id"
                    + " LEFT JOIN assets a ON a.asset_id = mr.asset_id "
                    + where
                    + " ORDER BY mr.next_due_on IS NULL, mr.next_due_on,"
                    + " mr.reminder_id LIMIT ? OFFSET ?",
                    rs -> new ReminderRow(rs.getLong(1), rs.getLong(2),
                            rs.getString(3), rs.getString(4),
                            rs.getString(5),
                            rs.getDate(6) == null ? null
                                    : rs.getDate(6).toLocalDate(),
                            rs.getDate(7) == null ? null
                                    : rs.getDate(7).toLocalDate(),
                            rs.getObject(8) == null ? null : rs.getLong(8),
                            rs.getString(9), rs.getTimestamp(10)),
                    shopId, st, st, s, (p - 1) * s),
                    total, p, s);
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
                throw new ErrsException.Validation(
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
}
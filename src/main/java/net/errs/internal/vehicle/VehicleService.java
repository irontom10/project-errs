package net.errs.internal.vehicle;

import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import net.errs.common.web.ListGrid;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import net.errs.engine.ErrsException;
import org.springframework.stereotype.Service;

/**
 * Vehicle/asset master data and ownership links. Historical work orders
 * and maintenance reminders are read-only views. Assets are a shared
 * population (no shop_id of their own), so the history views scope the
 * shop-owned rows (work_orders, maintenance_reminders) to the serving
 * shop — otherwise another shop's WOs for the same asset leak in.
 */
@Service
public class VehicleService {

    private final DataSource ds;
    private final long shopId;

    public VehicleService(DataSource ds, ShopContext shop) {
        this.ds = ds;
        this.shopId = shop.shopId();
    }

    public record VehicleRow(long id, String kind, String unit, String vin,
                             String serial, String make, String model,
                             String year, String engine, String trans,
                             String plate, String plateRegion, String color,
                             String notes) {}

    private static final String COLS =
            "SELECT asset_id, asset_kind, COALESCE(unit_number, ''),"
            + " COALESCE(vin, ''), COALESCE(serial_number, ''),"
            + " COALESCE(manufacturer, ''), COALESCE(model, ''),"
            + " COALESCE(CONCAT('', model_year), ''), COALESCE(engine, ''),"
            + " COALESCE(transmission, ''), COALESCE(license_plate, ''),"
            + " COALESCE(license_region, ''), COALESCE(color, ''),"
            + " COALESCE(notes, '') FROM assets WHERE deleted_at IS NULL";

    /** Grid columns for the Vehicle Search list. The asset key stays a
     *  navigation value (links), never a column. */
    public static List<ListGrid.Column> listColumns() {
        return List.of(
                new ListGrid.Column("unit", "Unit", "text",
                        "COALESCE(a.unit_number, '')"),
                new ListGrid.Column("vin", "VIN", "text",
                        "COALESCE(a.vin, '')"),
                new ListGrid.Column("make", "Make", "text",
                        "COALESCE(a.manufacturer, '')"),
                new ListGrid.Column("model", "Model", "text",
                        "COALESCE(a.model, '')"),
                new ListGrid.Column("year", "Year", "number",
                        "a.model_year"),
                new ListGrid.Column("plate", "Plate", "text",
                        "COALESCE(a.license_plate, '')"));
    }

    /** Shared vehicle grid query: COUNT and rows use ONE predicate,
     *  sorting applies before LIMIT, asset_id is the unique tie breaker.
     *  A null customerId lists the whole (shared, unscoped) asset
     *  population behind the general search; a customerId narrows to the
     *  customer's current ownership links (valid or open-ended). */
    public ListGrid.Page<VehicleRow> gridPage(Long customerId, int page,
                                              int size,
                                              Map<String, String> form) {
        int limit = ListGrid.size(size);
        var columns = listColumns();
        var sort = ListGrid.sort(form, columns, "unit");
        var filters = ListGrid.filters(form, columns);
        String order = ListGrid.orderBy(columns, sort, "a.asset_id");
        StringBuilder predicate = new StringBuilder(
                " FROM assets a WHERE a.deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        if (customerId == null) {
            String like = "%" + (form.get("q") == null ? ""
                    : form.get("q").trim()) + "%";
            predicate.append(" AND (COALESCE(a.vin, '') LIKE ?"
                    + " OR COALESCE(a.unit_number, '') LIKE ?"
                    + " OR COALESCE(a.manufacturer, '') LIKE ?"
                    + " OR COALESCE(a.model, '') LIKE ?"
                    + " OR COALESCE(a.serial_number, '') LIKE ?)");
            java.util.Collections.addAll(args, like, like, like, like, like);
        } else {
            predicate.append(" AND EXISTS (SELECT 1 FROM asset_customer_links l"
                    + " WHERE l.asset_id = a.asset_id AND l.customer_id = ?"
                    + " AND (l.valid_until IS NULL OR l.valid_until >"
                    + " CURRENT_DATE))");
            args.add(customerId);
        }
        predicate.append(filters.sql());
        args.addAll(filters.args());
        String where = predicate.toString();
        try (Connection c = ds.getConnection()) {
            Long n = EngineDb.querySingle(c,
                    "SELECT COUNT(*)" + where,
                    rs -> rs.getLong(1), args.toArray());
            long total = n == null ? 0 : n;
            int actual = ListGrid.page(page, total, limit);
            List<Object> params = new ArrayList<>(args);
            params.add(limit);
            params.add((long) (actual - 1) * limit);
            List<VehicleRow> rows = EngineDb.queryList(c,
                    "SELECT a.asset_id, a.asset_kind, COALESCE(a.unit_number, ''),"
                    + " COALESCE(a.vin, ''), COALESCE(a.serial_number, ''),"
                    + " COALESCE(a.manufacturer, ''), COALESCE(a.model, ''),"
                    + " COALESCE(CONCAT('', a.model_year), ''),"
                    + " COALESCE(a.engine, ''), COALESCE(a.transmission, ''),"
                    + " COALESCE(a.license_plate, ''),"
                    + " COALESCE(a.license_region, ''), COALESCE(a.color, ''),"
                    + " COALESCE(a.notes, '')" + where
                    + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    VehicleService::map, params.toArray());
            return new ListGrid.Page<>(rows, total, actual, limit);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicle grid failed", e);
        }
    }

    public List<VehicleRow> search(String q, int page, int size) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c, COLS
                    + " AND (vin LIKE ? OR unit_number LIKE ?"
                    + " OR manufacturer LIKE ? OR model LIKE ?"
                    + " OR serial_number LIKE ?) ORDER BY asset_id DESC"
                    + " LIMIT ? OFFSET ?",
                    VehicleService::map, like, like, like, like, like,
                    size, (long) Math.max(0, page) * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicle search failed", e);
        }
    }

    public long count(String q) {
        String like = "%" + (q == null ? "" : q.trim()) + "%";
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT COUNT(*) FROM assets WHERE deleted_at IS NULL"
                    + " AND (vin LIKE ? OR unit_number LIKE ?"
                    + " OR manufacturer LIKE ? OR model LIKE ?"
                    + " OR serial_number LIKE ?)",
                    rs -> rs.getLong(1), like, like, like, like, like);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicle count failed", e);
        }
    }

    public long countByCustomer(long customerId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.querySingle(c,
                    "SELECT COUNT(DISTINCT a.asset_id) FROM assets a"
                    + " JOIN asset_customer_links l ON l.asset_id = a.asset_id"
                    + " WHERE a.deleted_at IS NULL AND l.customer_id = ?"
                    + " AND (l.valid_until IS NULL OR l.valid_until > CURRENT_DATE)",
                    rs -> rs.getLong(1), customerId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("customer vehicle count failed", e);
        }
    }

    public List<VehicleRow> byCustomer(long customerId, int page, int size) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT DISTINCT a.asset_id, a.asset_kind,"
                    + " COALESCE(a.unit_number, ''), COALESCE(a.vin, ''),"
                    + " COALESCE(a.serial_number, ''), COALESCE(a.manufacturer,"
                    + " ''), COALESCE(a.model, ''), COALESCE(CONCAT('', a.model_year), ''),"
                    + " COALESCE(a.engine, ''), COALESCE(a.transmission, ''),"
                    + " COALESCE(a.license_plate, ''),"
                    + " COALESCE(a.license_region, ''), COALESCE(a.color, ''),"
                    + " COALESCE(a.notes, '') FROM assets a"
                    + " JOIN asset_customer_links l ON l.asset_id ="
                    + " a.asset_id WHERE a.deleted_at IS NULL"
                    + " AND l.customer_id = ?"
                    + " AND (l.valid_until IS NULL OR l.valid_until >"
                    + " CURRENT_DATE) ORDER BY a.asset_id DESC"
                    + " LIMIT ? OFFSET ?",
                    VehicleService::map, customerId, size,
                    (long) Math.max(0, page) * size);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicles by customer failed",
                    e);
        }
    }

    private static VehicleRow map(java.sql.ResultSet rs) throws SQLException {
        return new VehicleRow(rs.getLong(1), rs.getString(2),
                rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getString(11),
                rs.getString(12), rs.getString(13), rs.getString(14));
    }

    public VehicleRow get(long id) {
        try (Connection c = ds.getConnection()) {
            VehicleRow row = EngineDb.querySingle(c, COLS
                    + " AND asset_id = ?", VehicleService::map, id);
            if (row == null) {
                throw new ErrsException.NotFound("vehicle not found: " + id);
            }
            return row;
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicle get failed", e);
        }
    }

    public long create(Map<String, String> f) {
        require(f, "vin", "unit_number", "serial_number");
        try (Connection c = ds.getConnection()) {
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO assets (asset_kind, unit_number, vin,"
                    + " serial_number, manufacturer, model, model_year,"
                    + " engine, transmission, license_plate,"
                    + " license_region, color, notes)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    f.getOrDefault("kind", "vehicle"),
                    blank(f.get("unitNumber")), blank(f.get("vin")),
                    blank(f.get("serialNumber")), blank(f.get("make")),
                    blank(f.get("model")), year(f.get("year")),
                    blank(f.get("engine")), blank(f.get("transmission")),
                    blank(f.get("plate")), blank(f.get("plateRegion")),
                    blank(f.get("color")), blank(f.get("notes")));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicle insert failed", e);
        }
    }

    public void update(long id, Map<String, String> f) {
        get(id);
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "UPDATE assets SET unit_number = ?, vin = ?,"
                    + " serial_number = ?, manufacturer = ?, model = ?,"
                    + " model_year = ?, engine = ?, transmission = ?,"
                    + " license_plate = ?, license_region = ?, color = ?,"
                    + " notes = ? WHERE asset_id = ?",
                    blank(f.get("unitNumber")), blank(f.get("vin")),
                    blank(f.get("serialNumber")), blank(f.get("make")),
                    blank(f.get("model")), year(f.get("year")),
                    blank(f.get("engine")), blank(f.get("transmission")),
                    blank(f.get("plate")), blank(f.get("plateRegion")),
                    blank(f.get("color")), blank(f.get("notes")), id);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("vehicle update failed", e);
        }
    }

    /** Links an existing customer to an existing vehicle. */
    public long addLink(long assetId, long customerId, String kind,
                        String from, String until) {
        if (!List.of("owner", "operator", "bill_to", "other").contains(kind)) {
            throw new ErrsException.Validation(
                    "relationship kind must be owner/operator/bill_to/other");
        }
        if (until != null && !until.isBlank() && from != null
                && !from.isBlank() && until.compareTo(from) < 0) {
            throw new ErrsException.Validation(
                    "valid_until must not precede valid_from");
        }
        try (Connection c = ds.getConnection()) {
            return EngineDb.insertReturnKey(c,
                    "INSERT INTO asset_customer_links (asset_id,"
                    + " customer_id, relationship_kind, valid_from,"
                    + " valid_until) VALUES (?, ?, ?, ?, ?)",
                    assetId, customerId, kind, date(from), date(until));
        } catch (SQLException e) {
            throw new ErrsException.Invariant("link insert failed", e);
        }
    }

    /** Legacy frmVehicleTransfer: move the vehicle to another
     *  customer — end every currently valid link at the transfer
     *  date and open a new owner link from that date. */
    public void transfer(long assetId, long toCustomerId, String from) {
        String d = from == null || from.isBlank() ? null : from.trim();
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c,
                    "UPDATE asset_customer_links SET valid_until = ?"
                    + " WHERE asset_id = ?"
                    + " AND (valid_until IS NULL OR valid_until >"
                    + " CURRENT_DATE)",
                    d == null ? java.time.LocalDate.now() : date(d),
                    assetId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("link end failed", e);
        }
        addLink(assetId, toCustomerId, "owner", d, null);
    }

    public void endLink(long linkId, String until) {
        if (until == null || until.isBlank()) {
            throw new ErrsException.Validation("end date required");
        }
        try (Connection c = ds.getConnection()) {
            EngineDb.exec(c, "UPDATE asset_customer_links"
                    + " SET valid_until = ? WHERE link_id = ?",
                    date(until), linkId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("link update failed", e);
        }
    }

    public List<Map<String, Object>> links(long assetId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT l.link_id, l.relationship_kind,"
                    + " COALESCE(CONCAT(c.first_name, ' ', c.last_name), ''),"
                    + " COALESCE(c.company_name, ''), l.valid_from,"
                    + " l.valid_until FROM asset_customer_links l"
                    + " JOIN customers c ON c.customer_id = l.customer_id"
                    + " WHERE l.asset_id = ? ORDER BY l.valid_from",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("kind", rs.getString(2));
                        m.put("who", (rs.getString(3) + " "
                                + rs.getString(4)).trim());
                        m.put("from", rs.getString(5));
                        m.put("until", rs.getString(6));
                        return m;
                    }, assetId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("links failed", e);
        }
    }

    /** Service history: work orders referencing the vehicle. */
    public List<Map<String, Object>> serviceHistory(long assetId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT w.work_order_id, w.work_order_number, w.status,"
                    + " COALESCE(CONCAT('', w.received_at), ''), COALESCE(w.complaint, '')"
                    + " FROM work_orders w WHERE w.shop_id = ?"
                    + " AND w.asset_id = ?"
                    + " AND w.deleted_at IS NULL"
                    + " ORDER BY w.work_order_id DESC LIMIT 200",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("number", rs.getString(2));
                        m.put("status", rs.getString(3));
                        m.put("received", rs.getString(4));
                        m.put("complaint", rs.getString(5));
                        return m;
                    }, shopId, assetId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("history failed", e);
        }
    }

    /** Preventive maintenance reminders for the vehicle (read-only). */
    public List<Map<String, Object>> reminders(long assetId) {
        try (Connection c = ds.getConnection()) {
            return EngineDb.queryList(c,
                    "SELECT r.reminder_id, p.name,"
                    + " COALESCE(r.next_due_on, ''),"
                    + " COALESCE(r.next_due_mileage, ''),"
                    + " COALESCE(CONCAT('', r.next_due_hours), ''), r.status"
                    + " FROM maintenance_reminders r"
                    + " JOIN maintenance_plans p ON p.maintenance_plan_id ="
                    + " r.maintenance_plan_id WHERE r.shop_id = ?"
                    + " AND r.asset_id = ?"
                    + " ORDER BY r.reminder_id DESC",
                    rs -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getLong(1));
                        m.put("plan", rs.getString(2));
                        m.put("due", rs.getString(3));
                        m.put("miles", rs.getString(4));
                        m.put("hours", rs.getString(5));
                        m.put("status", rs.getString(6));
                        return m;
                    }, shopId, assetId);
        } catch (SQLException e) {
            // schema may name columns differently: degrade to empty list
            // only when the table/column set is absent, never silently
            // hide data errors for present tables
            throw new ErrsException.Invariant("reminders failed", e);
        }
    }

    private static void require(Map<String, String> f, String... keys) {
        boolean any = blank(f.get("vin")) != null
                || blank(f.get("unitNumber")) != null
                || blank(f.get("serialNumber")) != null;
        if (!any) {
            throw new ErrsException.Validation(
                    "vehicle needs a VIN, unit number or serial number");
        }
    }

    private static String blank(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private static Date date(String s) {
        return s == null || s.isBlank() ? null : Date.valueOf(s);
    }

    private static Short year(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Short.valueOf(s.trim());
        } catch (NumberFormatException e) {
            throw new ErrsException.Validation(
                    "model year must be numeric: " + s);
        }
    }
}
package net.errs.internal.system;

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

/** System/admin read-write views: shop settings, user management.
 *  Mutations go through plain EngineDb (no engine service for these). */
@Service
public class SystemService {

    private final DataSource ds;
    private final EngineHolder engines;

    public SystemService(DataSource ds, EngineHolder engines) {
        this.ds = ds;
        this.engines = engines;
    }

    /** Shop settings for the current shop. */
    public Map<String, Object> shopSettings() {
        return engines.engine().readTx(conn -> {
            Map<String, Object> m = new LinkedHashMap<>();
            var row = EngineDb.queryRow(conn,
                    "SELECT shop_id, name, address_line1, address_line2,"
                    + " city, region, postal_code, country_code,"
                    + " currency_code, phone, active FROM shops"
                    + " WHERE shop_id = ?",
                    engines.engine().config().shopId());
            if (row == null) {
                throw new ErrsException.Invariant(
                        "shop not found: " + engines.engine().config().shopId());
            }
            m.putAll(row);
            return m;
        });
    }

    /** Update shop settings. */
    public void updateShopSettings(Map<String, String> form) {
        try (Connection conn = ds.getConnection()) {
            EngineDb.exec(conn,
                    "UPDATE shops SET name = ?, address_line1 = ?,"
                    + " address_line2 = ?, city = ?, region = ?,"
                    + " postal_code = ?, country_code = ?,"
                    + " currency_code = ?, phone = ?, active = ?"
                    + " WHERE shop_id = ?",
                    form.get("name"), form.get("addressLine1"),
                    form.get("addressLine2"), form.get("city"),
                    form.get("region"), form.get("postalCode"),
                    form.getOrDefault("countryCode", "US"),
                    form.getOrDefault("currencyCode", "USD"),
                    form.get("phone"),
                    Boolean.parseBoolean(form.getOrDefault("active", "true")),
                    engines.engine().config().shopId());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("shop update failed", e);
        }
    }

    /** List all users (shop_users). */
    public List<Map<String, Object>> users() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT u.user_id, u.username, u.active,"
                + " u.created_at,"
                + " TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
                + " COALESCE(e.last_name, ''))) AS employee_name"
                + " FROM shop_users u LEFT JOIN employees e"
                + " ON e.employee_id = u.employee_id"
                + " ORDER BY u.username",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("username", rs.getString(2));
                    m.put("active", rs.getBoolean(3));
                    m.put("created", rs.getString(4));
                    m.put("employeeName", rs.getString(5));
                    return m;
                }));
    }

    /** Create a user. */
    public long createUser(String username, String password,
                           Long employeeId) {
        if (username == null || username.isBlank()) {
            throw new ErrsException.Validation("username required");
        }
        if (password == null || password.isBlank()) {
            throw new ErrsException.Validation("password required");
        }
        try (Connection conn = ds.getConnection()) {
            return EngineDb.insertReturnKey(conn,
                    "INSERT INTO shop_users (username, password_hash,"
                    + " employee_id, active) VALUES (?, ?, ?, TRUE)",
                    username.trim(), password, employeeId);
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) {
                throw new ErrsException.Duplicate(
                        "username already exists: " + username);
            }
            throw new ErrsException.Invariant("user create failed", e);
        }
    }

    /** Update a user (active flag, employee link). */
    public void updateUser(long userId, boolean active, Long employeeId) {
        try (Connection conn = ds.getConnection()) {
            EngineDb.exec(conn,
                    "UPDATE shop_users SET active = ?, employee_id = ?"
                    + " WHERE user_id = ?",
                    active, employeeId, userId);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("user update failed", e);
        }
    }

    /** List employees (for user-employee linking). */
    public List<Map<String, Object>> employees() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT employee_id, CONCAT(first_name, ' ', last_name)"
                + " AS name FROM employees"
                + " WHERE active = TRUE ORDER BY name",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("name", rs.getString(2));
                    return m;
                }));
    }
}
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** System/admin read-write views: shop settings, user management.
 *  Mutations go through plain EngineDb (no engine service for these).
 *  User accounts are shop-scoped (shop_users.shop_id = served shop) and
 *  passwords are BCrypt-hashed (legacy tblSecUsers stored plaintext —
 *  see DEPLOYMENT.md §4). */
@Service
public class SystemService {

    private final DataSource ds;
    private final EngineHolder engines;
    private final PasswordEncoder encoder;

    public SystemService(DataSource ds, EngineHolder engines,
                         PasswordEncoder encoder) {
        this.ds = ds;
        this.engines = engines;
        this.encoder = encoder;
    }

    /** True while no active account of the served shop has credentials
     *  set (first-run bootstrap window; see SetupController). */
    public boolean setupOpen() {
        try (Connection conn = ds.getConnection()) {
            Boolean initialized = EngineDb.querySingle(conn,
                    "SELECT auth_initialized FROM shops WHERE shop_id = ?",
                    rs -> rs.getBoolean(1), engines.engine().config().shopId());
            return Boolean.FALSE.equals(initialized);
        } catch (SQLException e) {
            throw new ErrsException.Invariant("setup check failed", e);
        }
    }

    /** Serialize first-owner creation on the shop row; never reopen initialized shops. */
    public void bootstrap(String username, String password, Long employeeId) {
        bootstrap(username, password, employeeId, null);
    }

    public void bootstrap(String username, String password, Long employeeId, String shopName) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new ErrsException.Validation("username and password required");
        }
        new EngineDb(ds).inTx(conn -> {
            long shopId = engines.engine().config().shopId();
            Boolean initialized = EngineDb.querySingle(conn,
                    "SELECT auth_initialized FROM shops WHERE shop_id = ? FOR UPDATE",
                    rs -> rs.getBoolean(1), shopId);
            if (!Boolean.FALSE.equals(initialized)) throw new ErrsException.State("setup closed");
            EngineDb.exec(conn, "INSERT INTO shop_users (username,password_hash,employee_id,active,shop_id,is_owner)"
                    + " VALUES (?,?,?,TRUE,?,TRUE)", username.trim(), encoder.encode(password), employeeId, shopId);
            if (shopName != null && !shopName.isBlank())
                EngineDb.exec(conn, "UPDATE shops SET name=? WHERE shop_id=?", shopName.trim(), shopId);
            EngineDb.exec(conn, "UPDATE shops SET auth_initialized = TRUE WHERE shop_id = ?", shopId);
            return null;
        });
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

    /** Legacy frmSysInformation: shop record + install counts. */
    public Map<String, Object> systemInfo() {
        Map<String, Object> m = new LinkedHashMap<>(shopSettings());
        m.put("userCount", engines.engine().readTx(conn -> EngineDb.querySingle(
                conn, "SELECT COUNT(*) FROM shop_users",
                rs -> rs.getLong(1))));
        m.put("migrationCount", engines.engine().readTx(conn ->
                EngineDb.querySingle(conn,
                        "SELECT COUNT(*) FROM schema_migrations",
                        rs -> rs.getLong(1))));
        m.put("syncRunCount", engines.engine().readTx(conn ->
                EngineDb.querySingle(conn,
                        "SELECT COUNT(*) FROM sync_runs",
                        rs -> rs.getLong(1))));
        return m;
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

    /** List all users of the served shop (shop_users). */
    public List<Map<String, Object>> users() {
        return engines.engine().readTx(conn -> EngineDb.queryList(conn,
                "SELECT u.user_id, u.username, u.active,"
                + " u.created_at,"
                + " (u.password_hash IS NOT NULL AND u.password_hash <> '')"
                + " AS has_password,"
                + " TRIM(CONCAT(COALESCE(e.first_name, ''), ' ',"
                + " COALESCE(e.last_name, ''))) AS employee_name"
                + " FROM shop_users u LEFT JOIN employees e"
                + " ON e.employee_id = u.employee_id"
                + " WHERE u.shop_id = ?"
                + " ORDER BY u.username",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("username", rs.getString(2));
                    m.put("active", rs.getBoolean(3));
                    m.put("created", rs.getString(4));
                    m.put("hasPassword", rs.getBoolean(5));
                    m.put("employeeName", rs.getString(6));
                    return m;
                }, engines.engine().config().shopId()));
    }

    /** Create a user for the served shop (BCrypt-hashed password). */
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
                    + " employee_id, active, shop_id)"
                    + " VALUES (?, ?, ?, TRUE, ?)",
                    username.trim(), encoder.encode(password), employeeId,
                    engines.engine().config().shopId());
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062 || "23505".equals(e.getSQLState())) {
                throw new ErrsException.Duplicate(
                        "username already exists: " + username);
            }
            throw new ErrsException.Invariant("user create failed", e);
        }
    }

    /** Set/reset a user's password (BCrypt). Shop-scoped. */
    public void resetPassword(long userId, String password) {
        if (password == null || password.isBlank()) {
            throw new ErrsException.Validation("password required");
        }
        try (Connection conn = ds.getConnection()) {
            var row = EngineDb.queryRow(conn,
                    "SELECT user_id FROM shop_users"
                    + " WHERE user_id = ? AND shop_id = ?",
                    userId, engines.engine().config().shopId());
            if (row == null) {
                throw new ErrsException.NotFound("user not found: " + userId);
            }
            EngineDb.exec(conn,
                    "UPDATE shop_users SET password_hash = ?"
                    + " WHERE user_id = ? AND shop_id = ?",
                    encoder.encode(password), userId,
                    engines.engine().config().shopId());
        } catch (SQLException e) {
            throw new ErrsException.Invariant("password reset failed", e);
        }
    }

    /** Update a user (active flag, employee link). Shop-scoped. */
    public void updateUser(long userId, boolean active, Long employeeId) {
        new EngineDb(ds).inTx(conn -> {
            long shopId=engines.engine().config().shopId();
            EngineDb.querySingle(conn,"SELECT shop_id FROM shops WHERE shop_id=? FOR UPDATE",rs->rs.getLong(1),shopId);
            var old=EngineDb.queryRow(conn,"SELECT active,employee_id,is_owner FROM shop_users WHERE user_id=? AND shop_id=? FOR UPDATE",userId,shopId);
            if(old==null)throw new ErrsException.NotFound("account not found");
            if(!active && Boolean.TRUE.equals(EngineDb.querySingle(conn,"SELECT (active AND is_owner) FROM shop_users WHERE user_id=? AND shop_id=?",rs->rs.getBoolean(1),userId,shopId))){
                long remaining=EngineDb.querySingle(conn,"SELECT COUNT(*) FROM shop_users WHERE shop_id=? AND user_id<>? AND active=TRUE AND is_owner=TRUE AND password_hash IS NOT NULL AND password_hash<>''",rs->rs.getLong(1),shopId,userId);
                if(remaining==0)throw new ErrsException.State("Cannot deactivate the last active owner");
            }
            EngineDb.exec(conn,"UPDATE shop_users SET active=?,employee_id=? WHERE user_id=? AND shop_id=?",active,employeeId,userId,shopId);
            net.errs.engine.EngineAudit.detail(conn,"ACCOUNT_UPDATE","shop_user/"+userId,
                    "active="+old.get("active")+"; employee="+old.get("employee_id"),
                    "active="+active+"; employee="+employeeId);
            return null;
        });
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
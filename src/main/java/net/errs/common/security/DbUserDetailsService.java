package net.errs.common.security;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import net.errs.engine.EngineDb;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Database-backed authentication (legacy tblSecUsers parity).
 *
 * <p>Legacy model: tblSecUsers (SecUserID, SecUser, SecPassoword) stored
 * plaintext credentials; login was a form check against that table. ERRS
 * keeps the account table (shop_users) but stores BCrypt hashes and adds
 * per-shop scoping, activation and per-module permissions (tblSec parity,
 * see {@link UserPermissions}).</p>
 *
 * <p>All rejection classes (unknown user, inactive account, wrong shop,
 * credentials never set) fail with the same generic error at the login
 * page — account existence and state are not disclosed to callers. The
 * specific reason is logged for administrators.</p>
 */
@Service
public class DbUserDetailsService implements UserDetailsService {

    private static final Logger log =
            LoggerFactory.getLogger(DbUserDetailsService.class);

    private final DataSource ds;
    private final ShopContext shops;

    public DbUserDetailsService(DataSource ds, ShopContext shops) {
        this.ds = ds;
        this.shops = shops;
    }

    @Override
    public UserDetails loadUserByUsername(String username)
            throws UsernameNotFoundException {
        try (Connection conn = ds.getConnection()) {
            var row = EngineDb.queryRow(conn,
                    "SELECT u.user_id, u.password_hash, u.active, u.shop_id"
                    + " FROM shop_users u WHERE u.username = ?",
                    username);
            if (row == null) {
                reject(username, "unknown user");
                throw new UsernameNotFoundException("invalid credentials");
            }
            long userId = ((Number) row.get("user_id")).longValue();
            String hash = (String) row.get("password_hash");
            // TINYINT(1) maps to Boolean via the MySQL connector; accept
            // both representations.
            Object act = row.get("active");
            boolean active = act instanceof Boolean b ? b
                    : ((Number) act).intValue() != 0;
            Object shopId = row.get("shop_id");
            if (!active) {
                reject(username, "account inactive");
                throw new UsernameNotFoundException("invalid credentials");
            }
            if (shopId == null
                    || ((Number) shopId).longValue() != shops.shopId()) {
                reject(username, "account not for shop " + shops.shopId());
                throw new UsernameNotFoundException("invalid credentials");
            }
            if (hash == null || hash.isBlank()) {
                reject(username, "credentials never set");
                throw new UsernameNotFoundException("invalid credentials");
            }
            return AuthUser.of(userId, username,
                    ((Number) shopId).longValue(), hash);
        } catch (SQLException e) {
            log.warn("login lookup failed for '{}': {}", username,
                    e.getMessage());
            throw new UsernameNotFoundException("user lookup failed");
        }
    }

    private void reject(String username, String reason) {
        log.warn("login rejected for '{}': {}", username, reason);
    }

    /** Authenticated principal: carries the account id for attribution
     *  and permission lookups (Spring's User cannot carry it). */
    public record AuthUser(long userId, String username, long shopId,
                           String passwordHash) implements UserDetails {

        public static AuthUser of(long userId, String username,
                                  long shopId, String hash) {
            return new AuthUser(userId, username, shopId, hash);
        }

        @Override
        public java.util.Collection<? extends GrantedAuthority>
                getAuthorities() {
            return java.util.List.of(new SimpleGrantedAuthority("ROLE_USER"));
        }

        @Override
        public String getPassword() {
            return passwordHash;
        }

        @Override
        public String getUsername() {
            return username;
        }
    }
}
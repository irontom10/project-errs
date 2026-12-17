package net.errs.internal.system;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Page-level coverage for frmScreenSorts (MockMvc dev profile,
 *  tagged self-cleaning fixtures in shop 363): page render, saved
 *  preference applied by the users grid, explicit click wins and
 *  persists, anonymous POST refused. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ScreenSortPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;

    private long userId;
    private long auditFloor;
    private MockHttpSession session;

    @BeforeEach
    void signIn() throws Exception {
        auditFloor = queryLong("SELECT COALESCE(MAX(event_id), 0)"
                + " FROM errs_audit_events");
        String username = "R8 Sort Fix " + System.nanoTime();
        // owner: /system/users is owner-only (PermissionInterceptor)
        exec("INSERT INTO shop_users (username, password_hash,"
                + " active, shop_id, is_owner) VALUES (?,?,TRUE,?,TRUE)",
                username,
                new org.springframework.security.crypto.bcrypt
                        .BCryptPasswordEncoder().encode("r8-pass"),
                shop.shopId());
        userId = queryLong("SELECT MAX(user_id) FROM shop_users");
        session = new MockHttpSession();
        mvc.perform(post("/login").session(session)
                        .param("username", username)
                        .param("password", "r8-pass"))
                .andExpect(status().is3xxRedirection());
    }

    @AfterEach
    void cleanUp() throws Exception {
        exec("DELETE FROM screen_sorts WHERE user_id = ?", userId);
        exec("DELETE FROM shop_users WHERE user_id = ?", userId);
        exec("DELETE FROM errs_audit_events WHERE event_id > ?",
                auditFloor);
    }

    private void exec(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }

    private long queryLong(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void pageRendersAndSavedSortDrivesTheGrid() throws Exception {
        mvc.perform(get("/system/screen-sorts").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Save a preference")));

        mvc.perform(post("/system/screen-sorts").session(session)
                        .param("gridKey", "users")
                        .param("fieldKey", "username")
                        .param("direction", "desc"))
                .andExpect(redirectedUrl("/system/screen-sorts?saved=users"));

        // the saved preference shows on the page
        mvc.perform(get("/system/screen-sorts").session(session))
                .andExpect(content().string(containsString("username")));

        // the users grid opens sorted by the saved preference
        mvc.perform(get("/system/users").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("aria-sort=\"descending\"")));
    }

    @Test
    void explicitClickWinsAndPersists() throws Exception {
        mvc.perform(get("/system/users?order=created:asc")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("aria-sort=\"ascending\"")));
        // persisted for the next plain visit
        mvc.perform(get("/system/users").session(session))
                .andExpect(content().string(
                        containsString("aria-sort=\"ascending\"")));
        Long saved = queryLong("SELECT COUNT(*) FROM screen_sorts"
                + " WHERE user_id = ? AND grid_key = 'users'"
                + " AND field_key = 'created'", userId);
        org.junit.jupiter.api.Assertions.assertEquals(1L, saved);
    }

    @Test
    void anonymousVisitorCannotSave() throws Exception {
        mvc.perform(post("/system/screen-sorts")
                        .param("gridKey", "users")
                        .param("fieldKey", "username")
                        .param("direction", "asc"))
                .andExpect(status().isConflict());
        mvc.perform(get("/system/users"))
                .andExpect(status().isOk());
    }
}

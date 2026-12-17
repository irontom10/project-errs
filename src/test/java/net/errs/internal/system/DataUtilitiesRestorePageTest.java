package net.errs.internal.system;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Page-level coverage for the restore tab (MockMvc dev profile,
 *  tagged self-cleaning fixtures in shop 363): the UI renders for
 *  the owner, a clerk is refused, and the shared server database
 *  refuses the restore BEFORE anything is touched (fail-closed). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class DataUtilitiesRestorePageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;

    private long ownerId;
    private long clerkId;
    private MockHttpSession session;

    @BeforeEach
    void signIn() throws Exception {
        ownerId = plant("R8 Restore Owner " + System.nanoTime(), true);
        clerkId = plant("R8 Restore Clerk " + System.nanoTime(), false);
        session = new MockHttpSession();
        mvc.perform(multipart("/login").session(session)
                        .param("username", username(ownerId))
                        .param("password", "r8-pass"))
                .andExpect(status().is3xxRedirection());
    }

    @AfterEach
    void cleanUp() throws Exception {
        exec("DELETE FROM screen_sorts WHERE user_id IN (?,?)",
                ownerId, clerkId);
        exec("DELETE FROM shop_users WHERE user_id IN (?,?)",
                ownerId, clerkId);
    }

    private String username(long id) throws Exception {
        return query("SELECT username FROM shop_users WHERE user_id = ?",
                id);
    }

    private long plant(String username, boolean owner) throws Exception {
        exec("INSERT INTO shop_users (username, password_hash,"
                + " active, shop_id, is_owner) VALUES (?,?,TRUE,?,?)",
                username, new BCryptPasswordEncoder().encode("r8-pass"),
                shop.shopId(), owner);
        return queryLong("SELECT MAX(user_id) FROM shop_users");
    }

    private MockMultipartFile snapshot() {
        return new MockMultipartFile("snapshot", "snap.sql",
                "text/plain",
                "INSERT INTO customers (company_name) VALUES ('x');\n"
                        .getBytes(StandardCharsets.UTF_8));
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

    private String query(String sql, Object... args) throws Exception {
        try (Connection c = ds.getConnection();
             var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    @Test
    void restoreTabRendersForOwner() throws Exception {
        mvc.perform(get("/system/data-utilities?tab=restore")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Restore database")))
                .andExpect(content().string(
                        containsString("name=\"snapshot\"")));
    }

    @Test
    void clerkIsRefused() throws Exception {
        MockHttpSession clerkSession = new MockHttpSession();
        mvc.perform(multipart("/login").session(clerkSession)
                        .param("username", username(clerkId))
                        .param("password", "r8-pass"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(multipart("/system/data-utilities/restore")
                        .session(clerkSession)
                        .file(snapshot())
                        .param("confirmWipe", "on")
                        .param("confirmToken", "WIPE"))
                .andExpect(status().isForbidden());
    }

    @Test
    void sharedServerDatabaseRefusesBeforeTouchingData() throws Exception {
        // dev profile serves the shared MySQL shop: the restore must
        // refuse (409) before any backup or delete runs.
        mvc.perform(multipart("/system/data-utilities/restore")
                        .session(session)
                        .file(snapshot())
                        .param("confirmWipe", "on")
                        .param("confirmToken", "WIPE"))
                .andExpect(status().isConflict());
    }
}

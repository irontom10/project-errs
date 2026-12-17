package net.errs.internal.system;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Page-level authorization for the frmStartWONumber surface
 *  (MockMvc dev profile, tagged self-cleaning fixtures in shop 363):
 *  document numbering is shop-wide, so like User Management and
 *  Groups it is owner-only even with System read access. Service-level
 *  proof lives in StartingNumbersTest. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class StartingNumbersPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    net.errs.common.web.ShopContext shop;

    private final List<Long> userIds = new ArrayList<>();
    private long auditFloor;

    @BeforeEach
    void captureAuditFloor() throws Exception {
        auditFloor = queryLong("SELECT COALESCE(MAX(event_id), 0)"
                + " FROM errs_audit_events");
    }

    @AfterEach
    void cleanUp() throws Exception {
        for (Long id : userIds) {
            exec("DELETE FROM shop_users WHERE user_id = ?", id);
        }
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

    private long plantUser(String username, boolean owner)
            throws Exception {
        exec("INSERT INTO shop_users (username, password_hash,"
                + " active, is_owner, shop_id) VALUES (?,?,TRUE,?,?)",
                username,
                new org.springframework.security.crypto.bcrypt
                        .BCryptPasswordEncoder().encode("r8-pass"),
                owner, shop.shopId());
        long id = queryLong("SELECT MAX(user_id) FROM shop_users");
        userIds.add(id);
        return id;
    }

    @Test
    void clerkIsForbiddenFromTheNumberSetup() throws Exception {
        String clerk = "R8 SN Clerk " + System.nanoTime();
        plantUser(clerk, false);
        // no permission rows -> deny-all -> not an explicit owner
        var session = new org.springframework.mock.web
                .MockHttpSession();
        mvc.perform(post("/login").session(session)
                        .param("username", clerk)
                        .param("password", "r8-pass"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/system/starting-numbers").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/system/starting-numbers").session(session)
                        .param("kind", "workorders")
                        .param("startValue", "77"))
                .andExpect(status().isForbidden());
    }

    @Test
    void ownerReachesTheNumberSetup() throws Exception {
        String owner = "R8 SN Owner " + System.nanoTime();
        plantUser(owner, true);
        var session = new org.springframework.mock.web
                .MockHttpSession();
        mvc.perform(post("/login").session(session)
                        .param("username", owner)
                        .param("password", "r8-pass"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/system/starting-numbers").session(session))
                .andExpect(status().isOk());
    }
}
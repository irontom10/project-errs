package net.errs.internal.system;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import net.errs.common.web.ShopContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Page-level coverage for the frmAddGroups/frmSecSettings surface
 *  (MockMvc dev profile, tagged self-cleaning fixtures in shop 363).
 *  Service-level proof lives in GroupsTest. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class GroupPageTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;
    @Autowired
    ShopContext shop;
    @Autowired
    GroupsService groups;

    private final List<Long> groupIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private long auditFloor;

    @BeforeEach
    void captureAuditFloor() throws Exception {
        auditFloor = queryLong("SELECT COALESCE(MAX(event_id), 0)"
                + " FROM errs_audit_events");
    }

    @AfterEach
    void cleanUp() throws Exception {
        for (Long id : groupIds) {
            try {
                groups.deleteGroup(id);
            } catch (net.errs.engine.ErrsException.NotFound e) {
                // already gone
            }
        }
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

    private long plantUser() throws Exception {
        exec("INSERT INTO shop_users (username, password_hash,"
                + " active, shop_id) VALUES (?,?,TRUE,?)",
                "R8 Grp Fix " + System.nanoTime(), "x", shop.shopId());
        long id = queryLong("SELECT MAX(user_id) FROM shop_users");
        userIds.add(id);
        return id;
    }

    @Test
    void pageRendersAndRunsTheFullGroupContract() throws Exception {
        mvc.perform(get("/system/groups"))
                .andExpect(status().isOk())
                .andExpect(content().string(
                        containsString("Add a group")));

        String created = mvc.perform(post("/system/groups")
                        .param("name", "R8 Page Group"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/system/groups?created=*"))
                .andReturn().getResponse().getRedirectedUrl();
        long groupId = Long.parseLong(
                created.substring(created.lastIndexOf('=') + 1));
        groupIds.add(groupId);

        long userId = plantUser();
        mvc.perform(post("/system/groups/" + groupId + "/members")
                        .param("userId", String.valueOf(userId)))
                .andExpect(redirectedUrl("/system/groups?member=" + groupId));
        mvc.perform(post("/system/groups/" + groupId + "/permissions")
                        .param("modules", "workorders"))
                .andExpect(redirectedUrl("/system/groups?perms=" + groupId));

        mvc.perform(get("/system/groups"))
                .andExpect(content().string(
                        containsString("R8 Page Group")));

        // empty name hits the legacy guard at the edge
        mvc.perform(post("/system/groups").param("name", " "))
                .andExpect(status().isBadRequest());
    }

    @Test
    void nonOwnerIsForbiddenFromTheGroupManager() throws Exception {
        // real form login (CsrfFormTokenTest pattern): the fixture
        // account has no permission rows -> deny-all -> 403 on
        // /system/groups (owner-only like /system/users).
        String username = "R8 Grp Login " + System.nanoTime();
        exec("INSERT INTO shop_users (username, password_hash,"
                + " active, shop_id) VALUES (?,?,TRUE,?)",
                username,
                new org.springframework.security.crypto.bcrypt
                        .BCryptPasswordEncoder().encode("r8-pass"),
                shop.shopId());
        userIds.add(queryLong("SELECT MAX(user_id) FROM shop_users"));
        var session = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/login").session(session)
                        .param("username", username)
                        .param("password", "r8-pass"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/system/groups").session(session))
                .andExpect(status().isForbidden());
        assertTrue(groups.listGroups().stream().noneMatch(
                g -> g.name().equals("R8 Page Group")));
    }
}

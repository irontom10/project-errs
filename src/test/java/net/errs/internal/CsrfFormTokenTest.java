package net.errs.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** CSRF coverage for page forms (bug-hunt-r2 sweep). The app profile
 *  keeps CSRF on (AppSecurityConfig default) and Thymeleaf only emits
 *  the hidden _csrf input for forms that use th:action; a plain
 *  action="/x" POST form silently dropped the token and would 403 on
 *  submit. Every state-changing form on the pages that had such gaps
 *  must render exactly one token. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("app")
class CsrfFormTokenTest {

    private static final Pattern CSRF_VALUE =
            Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]*)\"");

    @Autowired
    MockMvc mvc;
    @Autowired
    DataSource ds;

    private final BCryptPasswordEncoder encoder =
            new BCryptPasswordEncoder();
    private String username;
    private long userId;
    private MockHttpSession session;

    @BeforeEach
    void signIn() throws Exception {
        username = "csrf-r2-" + System.nanoTime();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO shop_users (username, password_hash,"
                     + " active, shop_id, is_owner) VALUES (?, ?, TRUE, 363, TRUE)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, username);
            ps.setString(2, encoder.encode("csrf-pass"));
            // is_owner: non-owner accounts without permission rows are
            // deny-all (migration 011); this test only needs page reads.
            ps.executeUpdate();
            try (var rs = ps.getGeneratedKeys()) {
                rs.next();
                userId = rs.getLong(1);
            }
        }
        session = new MockHttpSession();
        // Real form login: grab the session CSRF token, then sign in.
        MvcResult login = mvc.perform(get("/login").session(session))
                .andExpect(status().isOk()).andReturn();
        Matcher m = CSRF_VALUE.matcher(
                login.getResponse().getContentAsString());
        assertTrue(m.find(), "login form carries no CSRF token");
        mvc.perform(post("/login").session(session)
                        .param("_csrf", m.group(1))
                        .param("username", username)
                        .param("password", "csrf-pass"))
                .andExpect(status().is3xxRedirection());
    }

    @AfterEach
    void removeUser() throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM shop_users WHERE user_id = ?")) {
            ps.setLong(1, userId);
            ps.executeUpdate();
        }
    }

    private void assertAllPostFormsCarryCsrf(String url) throws Exception {
        String html = mvc.perform(get(url).session(session))
                .andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        int postForms = count(html, "method=\"post\"");
        int tokens = count(html, "name=\"_csrf\"");
        assertTrue(postForms > 0, url + " renders no POST forms");
        assertEquals(postForms, tokens,
                () -> url + ": " + (postForms - tokens)
                        + " POST form(s) missing the CSRF token");
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }

    @Test
    void systemPagesRenderCsrfTokensOnEveryPostForm() throws Exception {
        assertAllPostFormsCarryCsrf("/system/zip-codes");
        assertAllPostFormsCarryCsrf("/system/vehicle-catalog");
    }

    @Test
    void laborAndReminderPagesRenderCsrfTokensOnEveryPostForm()
            throws Exception {
        assertAllPostFormsCarryCsrf("/labor/tracks");
        assertAllPostFormsCarryCsrf("/reminders/new");
    }
}

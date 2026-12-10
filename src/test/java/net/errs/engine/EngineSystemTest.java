package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.Map;
import net.errs.internal.system.SystemService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** System/Admin: shop settings read/update, user CRUD, validation. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class EngineSystemTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    SystemService system;

    private MvcResult call(String url, Object body, int expected)
            throws Exception {
        return mvc.perform(post(url)
                .contentType("application/json")
                .content(mapper.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn();
    }

    @Test
    void shopSettingsReadable() throws Exception {
        mvc.perform(get("/api/v1/system/settings"))
                .andExpect(status().isOk());
        var settings = system.shopSettings();
        assertTrue(settings.get("name") != null);
    }

    @Test
    void shopSettingsUpdate() throws Exception {
        var before = system.shopSettings();
        String oldName = (String) before.get("name");
        call("/api/v1/system/settings", Map.of(
                "name", "TEST SHOP UPDATE",
                "countryCode", "US", "currencyCode", "USD",
                "active", "true"), 200);
        var after = system.shopSettings();
        assertEquals("TEST SHOP UPDATE", after.get("name"));
        // restore
        call("/api/v1/system/settings", Map.of(
                "name", oldName,
                "countryCode", "US", "currencyCode", "USD",
                "active", "true"), 200);
    }

    @Test
    void userCrud() throws Exception {
        String uname = "TESTUSER-" + System.nanoTime();
        MvcResult created = call("/api/v1/system/users",
                Map.of("username", uname, "password", "test123"), 200);
        long userId = Long.parseLong(created.getResponse()
                .getContentAsString().replaceAll("\\D+", ""));
        assertTrue(userId > 0);

        // update user (toggle active)
        call("/api/v1/system/users/" + userId,
                Map.of("active", "false"), 200);

        // duplicate username rejected
        call("/api/v1/system/users",
                Map.of("username", uname, "password", "other"), 409);

        // blank username rejected
        call("/api/v1/system/users",
                Map.of("username", "", "password", "x"), 400);
    }

    @Test
    void pagesRender() throws Exception {
        mvc.perform(get("/system")).andExpect(status().isOk());
        mvc.perform(get("/system/settings")).andExpect(status().isOk());
        mvc.perform(get("/system/users")).andExpect(status().isOk());
    }
}
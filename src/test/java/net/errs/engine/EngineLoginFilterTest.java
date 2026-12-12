package net.errs.engine;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import jakarta.servlet.Filter;
import net.errs.common.security.AuthConfig;
import net.errs.common.security.DevSecurityConfig;
import net.errs.common.security.AppSecurityConfig;
import net.errs.common.security.LoginController;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** Real security filters, isolated MVC context, no database or network. */
class EngineLoginFilterTest {
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    @EnableWebMvc
    static class Fixture {
        @Bean
        UserDetailsService users(PasswordEncoder encoder) {
            return new InMemoryUserDetailsManager(User.withUsername("fixture")
                    .password(encoder.encode("fixture-password"))
                    .roles("USER").build());
        }
        @Bean
        LoginController loginController() { return new LoginController(); }
    }

    private AnnotationConfigWebApplicationContext context(String profile) {
        var ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        ctx.getEnvironment().setActiveProfiles(profile);
        // Isolated context: no application.properties. DevSecurityConfig
        // requires an explicit loopback server.address.
        ctx.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.MapPropertySource("test",
                        java.util.Map.of("server.address", "127.0.0.1")));
        ctx.register(Fixture.class, AuthConfig.class, DevSecurityConfig.class,
                AppSecurityConfig.class);
        ctx.refresh();
        return ctx;
    }

    @Test
    void devPostLoginUsesRealAuthenticationRatherThanMvc405() throws Exception {
        try (var ctx = context("dev")) {
            var mvc = MockMvcBuilders.webAppContextSetup(ctx)
                    .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class))
                    .build();
            var good = mvc.perform(post("/login")
                    .param("username", "fixture")
                    .param("password", "fixture-password")).andReturn();
            assertEquals(302, good.getResponse().getStatus());
            assertTrue(good.getResponse().getRedirectedUrl().endsWith("/"));
            assertNotNull(good.getRequest().getSession(false));
            assertNotNull(good.getRequest().getSession(false)
                    .getAttribute("SPRING_SECURITY_CONTEXT"));

            var bad = mvc.perform(post("/login")
                    .param("username", "fixture")
                    .param("password", "wrong")).andReturn();
            assertEquals(302, bad.getResponse().getStatus());
            assertTrue(bad.getResponse().getRedirectedUrl().endsWith("/login?error"));
            var session = bad.getRequest().getSession(false);
            assertTrue(session == null
                    || session.getAttribute("SPRING_SECURITY_CONTEXT") == null);
        }
    }

    @Test
    void appLoginStillRequiresCsrf() throws Exception {
        try (var ctx = context("app")) {
            var mvc = MockMvcBuilders.webAppContextSetup(ctx)
                    .addFilters(ctx.getBean("springSecurityFilterChain", Filter.class))
                    .build();
            assertEquals(403, mvc.perform(post("/login")
                    .param("username", "fixture")
                    .param("password", "fixture-password"))
                    .andReturn().getResponse().getStatus());
        }
    }
}

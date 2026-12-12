package net.errs.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.List;
import net.errs.common.security.LoginController;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class EngineLoginControllerTest {
    private final LoginController controller = new LoginController();

    @Test
    void unauthenticatedRequestRendersLogin() {
        assertEquals("internal/pages/home/login", controller.login(null));
        assertEquals("internal/pages/home/login", controller.login(
                UsernamePasswordAuthenticationToken.unauthenticated("user", "password")));
    }

    @Test
    void anonymousTokenDoesNotRedirectToProtectedHome() {
        var anonymous = new AnonymousAuthenticationToken("test-key", "anonymousUser",
                List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS")));
        assertEquals("internal/pages/home/login", controller.login(anonymous));
    }

    @Test
    void authenticatedUserRedirectsHome() {
        var auth = UsernamePasswordAuthenticationToken.authenticated("user", null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        assertEquals("redirect:/", controller.login(auth));
    }
}

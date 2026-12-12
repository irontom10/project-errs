package net.errs.common.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the login page that {@link AppSecurityConfig} (profile !dev)
 * redirects unauthenticated users to. The POST itself is handled by
 * Spring Security's default form-login processing (POST /login with
 * username/password); this controller only renders the form.
 */
@Controller
public class LoginController {

    @GetMapping("/login")
    public String login(Authentication auth) {
        if (auth != null && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken)) {
            return "redirect:/";
        }
        return "internal/pages/home/login";
    }
}
package net.errs.common.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Renders the login page. Both security profiles register form-login
 * processing for POST /login (username/password). The app profile requires
 * authentication; dev permits anonymous local development requests but
 * explicit sign-in still checks real credentials.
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
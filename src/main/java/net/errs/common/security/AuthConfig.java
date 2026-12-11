package net.errs.common.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Password encoding for database-backed accounts (legacy tblSecUsers
 * stored plaintext; ERRS stores BCrypt hashes — a deliberate security
 * improvement over the legacy model, documented in DEPLOYMENT.md §4).
 *
 * <p>Spring Security's InitializeUserDetailsBeanManagerConfigurer wires
 * the unique {@link DbUserDetailsService} + this encoder into the default
 * DaoAuthenticationProvider used by form login.</p>
 */
@Configuration
public class AuthConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
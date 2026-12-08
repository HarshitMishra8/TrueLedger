package com.trueledger.security.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import com.trueledger.common.user.Role;
import com.trueledger.security.domain.User;
import com.trueledger.security.repository.UserRepository;

/**
 * Creates the first ADMIN at startup from TRUELEDGER_ADMIN_EMAIL / TRUELEDGER_ADMIN_PASSWORD,
 * if both are set and that email does not exist yet. Idempotent across restarts.
 *
 * <p>Not a Flyway migration: migrations are committed to git, and a password (even hashed)
 * does not belong there. An existing CUSTOMER with that email is NOT promoted (logged instead):
 * silently granting admin rights to an existing login would be a privilege escalation.
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final AuthService auth;
    private final UserRepository users;
    private final String email;
    private final String password;

    public AdminBootstrap(AuthService auth, UserRepository users,
            @Value("${trueledger.security.admin.email:}") String email,
            @Value("${trueledger.security.admin.password:}") String password) {
        this.auth = auth;
        this.users = users;
        this.email = email;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isBlank() || password.isBlank()) {
            return;
        }
        if (password.length() < 12) {
            throw new IllegalStateException("TRUELEDGER_ADMIN_PASSWORD must be at least 12 characters");
        }
        users.findByEmail(User.normalizeEmail(email)).ifPresentOrElse(
                existing -> {
                    if (existing.getRole() != Role.ADMIN) {
                        log.warn("Admin bootstrap: {} exists as {}; not promoted", existing.getEmail(), existing.getRole());
                    }
                },
                () -> {
                    User admin = auth.create(email, password, Role.ADMIN);
                    log.info("Admin bootstrap: created admin {}", admin.getEmail()); // never log the password
                });
    }
}

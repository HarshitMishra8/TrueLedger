package com.trueledger.security.service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.common.user.Role;
import com.trueledger.security.domain.User;
import com.trueledger.security.repository.UserRepository;
import com.trueledger.security.service.AuthExceptions.EmailAlreadyRegistered;
import com.trueledger.security.service.AuthExceptions.InvalidCredentials;
import com.trueledger.security.service.AuthExceptions.PasswordTooLong;

/** Registration and login. */
@Service
public class AuthService {

    static final int MAX_PASSWORD_BYTES = 72;

    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final Clock clock;
    /**
     * A real hash of a random value. Login for an UNKNOWN email still runs one BCrypt check
     * against it, so "no such user" takes as long as "wrong password" (~tens of ms) and response
     * timing does not reveal which emails are registered.
     */
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder passwords, TokenService tokens, Clock clock) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.clock = clock;
        this.dummyHash = passwords.encode(java.util.UUID.randomUUID().toString());
    }

    /** New CUSTOMER. Admins are never self-registered (see AdminBootstrap). */
    @Transactional
    public User register(String email, String rawPassword) {
        return create(email, rawPassword, Role.CUSTOMER);
    }

    @Transactional
    public User create(String email, String rawPassword, Role role) {
        requireBcryptLength(rawPassword);
        String normalized = User.normalizeEmail(email);
        if (users.existsByEmail(normalized)) {
            throw new EmailAlreadyRegistered();
        }
        try {
            // Flush now: two simultaneous registrations of one email both pass existsByEmail; the
            // second INSERT then hits uq_users_email right here, inside this try, giving 409.
            return users.saveAndFlush(User.create(normalized, passwords.encode(rawPassword), role, clock.instant()));
        } catch (DataIntegrityViolationException e) { // lost a race with an identical registration
            throw new EmailAlreadyRegistered();
        }
    }

    @Transactional(readOnly = true)
    public TokenService.IssuedToken login(String email, String rawPassword) {
        requireBcryptLength(rawPassword);
        User user = users.findByEmail(User.normalizeEmail(email)).orElse(null);
        if (user == null) {
            passwords.matches(rawPassword, dummyHash); // equalize timing, result ignored
            throw new InvalidCredentials();
        }
        if (!passwords.matches(rawPassword, user.getPasswordHash())) {
            throw new InvalidCredentials();
        }
        return tokens.issue(user.getId(), user.getRole());
    }

    private static void requireBcryptLength(String rawPassword) {
        if (rawPassword.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new PasswordTooLong();
        }
    }
}

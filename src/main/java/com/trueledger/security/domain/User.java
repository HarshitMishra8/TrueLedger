package com.trueledger.security.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import com.trueledger.common.user.Role;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A person who can log in. The password is stored only as a slow, salted hash (BCrypt). */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "email", nullable = false, updatable = false, length = 320)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 16)
    private Role role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected User() {
    }

    /**
     * @param email        already normalized (trimmed, lower-case): see {@link #normalizeEmail}
     * @param passwordHash output of the PasswordEncoder, never a raw password
     */
    public static User create(String email, String passwordHash, Role role, Instant now) {
        if (role == Role.SYSTEM) {
            throw new IllegalArgumentException("SYSTEM is not a user role"); // also ck_users_role
        }
        User user = new User();
        user.email = Objects.requireNonNull(email, "email");
        user.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
        user.role = Objects.requireNonNull(role, "role");
        user.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        return user;
    }

    /** One canonical form, so "Riya@X.com " and "riya@x.com" are the same login (ck_users_email_lowercase). */
    public static String normalizeEmail(String email) {
        return email.strip().toLowerCase(java.util.Locale.ROOT);
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public Role getRole() {
        return role;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

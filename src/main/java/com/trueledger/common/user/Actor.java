package com.trueledger.common.user;

import java.util.Objects;
import java.util.UUID;

/**
 * Who performs an operation, passed explicitly into services (never read from a static
 * context there), so authorization rules are plain, testable Java.
 *
 * @param userId the authenticated user's id; null only for {@link #SYSTEM}
 */
public record Actor(UUID userId, Role role) {

    /** In-process work with no human behind it. Records initiated_by = NULL. */
    public static final Actor SYSTEM = new Actor(null, Role.SYSTEM);

    public Actor {
        Objects.requireNonNull(role, "role");
        if ((role == Role.SYSTEM) != (userId == null)) {
            throw new IllegalArgumentException("Only SYSTEM has no user id");
        }
    }

    public static Actor customer(UUID userId) {
        return new Actor(Objects.requireNonNull(userId, "userId"), Role.CUSTOMER);
    }

    public static Actor admin(UUID userId) {
        return new Actor(Objects.requireNonNull(userId, "userId"), Role.ADMIN);
    }

    /** May act on any account. */
    public boolean isPrivileged() {
        return role == Role.ADMIN || role == Role.SYSTEM;
    }

    /** Owner, or privileged. A null owner (system account) is never "owned" by a customer. */
    public boolean canAccess(UUID ownerUserId) {
        return isPrivileged() || (ownerUserId != null && ownerUserId.equals(userId));
    }
}

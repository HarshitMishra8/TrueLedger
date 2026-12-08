package com.trueledger.security.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.repository.Repository;

import com.trueledger.security.domain.User;

/** No delete: users are referenced by ledger history (initiated_by) and idempotency records. */
public interface UserRepository extends Repository<User, UUID> {

    /** INSERT immediately, so a duplicate email fails HERE (uq_users_email), not later at commit. */
    User saveAndFlush(User user);

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);
}

package com.trueledger.idempotency.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.trueledger.idempotency.domain.IdempotencyRecord;

public interface IdempotencyRecordRepository extends Repository<IdempotencyRecord, UUID> {

    /**
     * INSERT now (flush), not at commit: the INSERT is what claims the key. A concurrent
     * request with the same key blocks right here on uq_idempotency_user_key until we
     * commit or roll back, before it touches any account.
     */
    IdempotencyRecord saveAndFlush(IdempotencyRecord record);

    Optional<IdempotencyRecord> findByUserIdAndIdempotencyKey(UUID userId, String idempotencyKey);

    /** Housekeeping: once expired, a key may be used again for a NEW operation. */
    @Modifying
    @Query("DELETE FROM IdempotencyRecord r WHERE r.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}

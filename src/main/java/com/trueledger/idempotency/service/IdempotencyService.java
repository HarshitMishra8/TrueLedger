package com.trueledger.idempotency.service;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;
import com.trueledger.idempotency.domain.IdempotencyKey;
import com.trueledger.idempotency.domain.IdempotencyRecord;
import com.trueledger.idempotency.repository.IdempotencyRecordRepository;

/**
 * Makes a request safe to retry: the work runs at most once per (user, Idempotency-Key);
 * every retry gets the stored response.
 *
 * <p>Transaction 1 (the work):
 * <ol>
 *   <li>INSERT the record and flush. This claims the key. A concurrent duplicate blocks on
 *       the unique index right here, before touching any account;</li>
 *   <li>do the work (it joins this transaction: lock accounts, post entries);</li>
 *   <li>store the response on the record (UPDATE);</li>
 *   <li>COMMIT: the money and the stored response become visible together, or neither does.</li>
 * </ol>
 * If the INSERT fails on {@value #UNIQUE_CONSTRAINT} (the key exists, or a concurrent request
 * just committed it), transaction 1 is aborted (PostgreSQL rejects any further statement in
 * it), so transaction 2, read-only, loads the stored record and replays it, or answers 422 if
 * the key was used for a different request.
 *
 * <p>v1 semantics: a FAILED request (e.g. insufficient funds) rolls back completely, record
 * included, so a retry with the same key is a fresh attempt. Stripe instead stores failures
 * and replays the error; see docs/PROGRESS.md (M7) for the trade-off.
 *
 * <p>Deliberately NOT {@code @Transactional}: it manages its own transactions, and must not
 * be called inside an existing one (enforced).
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    public static final Duration TTL = Duration.ofHours(24);
    static final String UNIQUE_CONSTRAINT = "uq_idempotency_user_key";
    private static final String UNIQUE_VIOLATION = "23505";

    private final IdempotencyRecordRepository records;
    private final TransactionTemplate workTx;
    private final TransactionTemplate replayTx;
    private final Clock clock;

    public IdempotencyService(IdempotencyRecordRepository records, PlatformTransactionManager txManager, Clock clock) {
        this.records = records;
        this.workTx = new TransactionTemplate(txManager);
        this.replayTx = new TransactionTemplate(txManager);
        this.replayTx.setReadOnly(true);
        this.clock = clock;
    }

    /** What identifies an idempotent request. {@code requestHash} comes from RequestHasher. */
    public record Request(UUID userId, IdempotencyKey key, String endpoint, String requestHash) {
        public Request {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(endpoint, "endpoint");
            Objects.requireNonNull(requestHash, "requestHash");
        }
    }

    /**
     * Runs {@code work} at most once for this user and key.
     *
     * @param work does the operation inside the current transaction and returns the response
     *             to store; any exception rolls everything back (no record is kept)
     * @return the fresh response, or the stored one ({@code replayed = true})
     * @throws IdempotencyKeyReusedException if the key was used for a different request
     */
    public IdempotentResponse execute(Request request, Supplier<IdempotentResponse> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // Joining an outer transaction would let a duplicate-key error poison it.
            throw new IllegalStateException("IdempotencyService.execute must not run inside a transaction");
        }
        try {
            return workTx.execute(status -> {
                IdempotencyRecord record = records.saveAndFlush(IdempotencyRecord.start(
                        request.userId(), request.key(), request.requestHash(), request.endpoint(),
                        clock.instant(), TTL));
                IdempotentResponse response = work.get();
                record.complete(response.transactionId(), response.status(), response.jsonBody());
                return response;
            });
        } catch (DataIntegrityViolationException e) {
            if (!isOurUniqueViolation(e)) {
                throw e;
            }
            return replay(request);
        }
    }

    private IdempotentResponse replay(Request request) {
        return replayTx.execute(status -> {
            IdempotencyRecord record = records
                    .findByUserIdAndIdempotencyKey(request.userId(), request.key().value())
                    // Rare: the record was cleaned up between our failed INSERT and this read.
                    .orElseThrow(IdempotencyService::retryLater);
            if (!record.matches(request.requestHash())) {
                throw new IdempotencyKeyReusedException();
            }
            if (!record.isCompleted()) {
                // Cannot happen with same-transaction completion; defensive.
                throw retryLater();
            }
            log.info("Idempotent replay of transaction {} for endpoint {}", record.getTransactionId(), record.getEndpoint());
            return new IdempotentResponse(record.getResponseStatus(), record.getTransactionId(),
                    record.getResponseBody(), true);
        });
    }

    /** Daily-ish housekeeping (see IdempotencyCleanupJob). After this, an old key is free again. */
    @Transactional
    public int deleteExpired() {
        return records.deleteExpired(clock.instant());
    }

    /**
     * True only for a unique violation on uq_idempotency_user_key, never for other constraints
     * (e.g. a CHECK failing inside the work must surface as itself, not as a replay).
     * Uses Hibernate's parsed constraint name, falling back to SQLSTATE 23505 + the name in the
     * message, so app code does not depend on the PostgreSQL driver classes.
     */
    static boolean isOurUniqueViolation(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException cve && cve.getConstraintName() != null) {
                return UNIQUE_CONSTRAINT.equalsIgnoreCase(cve.getConstraintName());
            }
            if (t instanceof SQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                return sql.getMessage() != null && sql.getMessage().contains(UNIQUE_CONSTRAINT);
            }
        }
        return false;
    }

    private static ApiException retryLater() {
        return new ApiException(ErrorCode.CONCURRENCY_CONFLICT, "Please retry the request") { };
    }
}

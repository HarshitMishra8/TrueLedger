package com.trueledger.idempotency.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One idempotent request: "user U sent key K for request R; here is the response we gave".
 *
 * <p>Lifecycle, all inside ONE database transaction:
 * {@link #start} (INSERT, unique on user + key) -> the money moves -> {@link #complete}
 * (UPDATE with the response) -> COMMIT. Other transactions therefore only ever see completed
 * records; a failed request rolls back and leaves no record at all.
 */
@Entity
@Table(name = "idempotency_records")
public class IdempotencyRecord {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 255)
    private String idempotencyKey;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "request_hash", nullable = false, updatable = false, length = 64)
    private String requestHash;

    @Column(name = "endpoint", nullable = false, updatable = false, length = 255)
    private String endpoint;

    @Column(name = "transaction_id")
    private UUID transactionId;

    @Column(name = "response_status")
    private Integer responseStatus;

    /** The exact response body we returned, as JSON (PostgreSQL JSONB). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_body")
    private String responseBody;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    protected IdempotencyRecord() {
    }

    private IdempotencyRecord(UUID userId, IdempotencyKey key, String requestHash, String endpoint,
            Instant now, Duration ttl) {
        this.userId = userId;
        this.idempotencyKey = key.value();
        this.requestHash = requestHash;
        this.endpoint = endpoint;
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
        this.expiresAt = this.createdAt.plus(ttl);
    }

    /** A new, not yet completed record. Persisting it claims the key. */
    public static IdempotencyRecord start(UUID userId, IdempotencyKey key, String requestHash, String endpoint,
            Instant now, Duration ttl) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(requestHash, "requestHash");
        Objects.requireNonNull(endpoint, "endpoint");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive"); // ck_idempotency_expiry
        }
        return new IdempotencyRecord(userId, key, requestHash, endpoint, now, ttl);
    }

    /** Stores the response, in the same transaction as the work it describes. */
    public void complete(UUID transactionId, int responseStatus, String responseBody) {
        if (isCompleted()) {
            throw new IllegalStateException("Idempotency record already completed");
        }
        this.transactionId = Objects.requireNonNull(transactionId, "transactionId");
        this.responseStatus = responseStatus;
        this.responseBody = Objects.requireNonNull(responseBody, "responseBody");
    }

    public boolean isCompleted() {
        return responseStatus != null;
    }

    public boolean matches(String otherRequestHash) {
        return requestHash.equals(otherRequestHash);
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public Integer getResponseStatus() {
        return responseStatus;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}

package com.trueledger.ledger.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Header of one business event (deposit, transfer, ...). Its entries are {@link LedgerEntry} rows.
 *
 * <p>{@code @Immutable}: Hibernate never issues an UPDATE for it, even if a field is changed in
 * memory. The database also forbids UPDATE/DELETE (V2 triggers, V3 grants). Mistakes are
 * corrected with a new REVERSAL transaction, never by editing this row.
 */
@Entity
@Immutable
@Table(name = "ledger_transactions")
public class LedgerTransaction {

    private static final int MAX_DESCRIPTION = 500;   // matches VARCHAR(500)
    private static final int MAX_IDEMPOTENCY_KEY = 255;

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 16)
    private TransactionType type;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    /** Only for REVERSAL: the transaction being reversed (UNIQUE in the DB: reversed at most once). */
    @Column(name = "reverses_transaction_id")
    private UUID reversesTransactionId;

    @Column(name = "idempotency_key", length = MAX_IDEMPOTENCY_KEY)
    private String idempotencyKey;

    /** The user who initiated it. NULL until M10 adds authentication. */
    @Column(name = "initiated_by")
    private UUID initiatedBy;

    @Column(name = "description", length = MAX_DESCRIPTION)
    private String description;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerTransaction() {
    }

    private LedgerTransaction(TransactionType type, String currency, UUID reversesTransactionId,
            String idempotencyKey, UUID initiatedBy, String description, Instant now) {
        this.type = type;
        this.currency = currency;
        this.reversesTransactionId = reversesTransactionId;
        this.idempotencyKey = idempotencyKey;
        this.initiatedBy = initiatedBy;
        this.description = description;
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Creates a header. Mirrors the V1 CHECK constraints so violations surface as clear
     * exceptions here instead of constraint errors at flush.
     */
    public static LedgerTransaction create(TransactionType type, String currency, UUID reversesTransactionId,
            String idempotencyKey, UUID initiatedBy, String description, Instant now) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(now, "now");
        // ck_ledger_transactions_reversal_link: REVERSAL <=> points at what it reverses.
        if ((type == TransactionType.REVERSAL) != (reversesTransactionId != null)) {
            throw new LedgerInvariantViolationException(
                    "Only a REVERSAL may (and must) reference the transaction it reverses");
        }
        if (description != null && description.length() > MAX_DESCRIPTION) {
            throw new LedgerInvariantViolationException("Description longer than " + MAX_DESCRIPTION);
        }
        if (idempotencyKey != null && idempotencyKey.length() > MAX_IDEMPOTENCY_KEY) {
            throw new LedgerInvariantViolationException("Idempotency key longer than " + MAX_IDEMPOTENCY_KEY);
        }
        return new LedgerTransaction(type, currency, reversesTransactionId, idempotencyKey, initiatedBy, description, now);
    }

    public UUID getId() {
        return id;
    }

    public TransactionType getType() {
        return type;
    }

    public String getCurrency() {
        return currency;
    }

    public UUID getReversesTransactionId() {
        return reversesTransactionId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public UUID getInitiatedBy() {
        return initiatedBy;
    }

    public String getDescription() {
        return description;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

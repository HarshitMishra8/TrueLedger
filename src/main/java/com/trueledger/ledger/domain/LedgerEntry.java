package com.trueledger.ledger.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.trueledger.common.money.Money;

/**
 * One debit or credit line: the source of truth for every balance. Immutable (see
 * {@link LedgerTransaction}).
 *
 * <p>Plain UUID columns instead of JPA relationships ({@code @ManyToOne}): entries are
 * written once and read in bulk, so lazy-loading proxies would add complexity for nothing.
 */
@Entity
@Immutable
@Table(name = "ledger_entries")
public class LedgerEntry {

    /** DB identity (GENERATED ALWAYS): gives a dense per-account order for keyset pagination. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false)
    private UUID transactionId;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 6)
    private EntryDirection direction;

    /** Paise, always > 0 (ck_ledger_entries_amount_positive). */
    @Column(name = "amount", nullable = false)
    private long amount;

    /** The account's balance right after this entry, in paise, normal-side terms. */
    @Column(name = "balance_after", nullable = false)
    private long balanceAfter;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerEntry() {
    }

    private LedgerEntry(UUID transactionId, AppliedPosting applied, Instant now) {
        Posting p = applied.posting();
        this.transactionId = transactionId;
        this.accountId = p.accountId();
        this.direction = p.direction();
        this.amount = p.amount().minorUnits();
        this.balanceAfter = applied.balanceAfter().minorUnits();
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    /** Builds the row for a posting the {@link LedgerEngine} has applied. */
    public static LedgerEntry of(UUID transactionId, AppliedPosting applied, Instant now) {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(applied, "applied");
        Objects.requireNonNull(now, "now");
        return new LedgerEntry(transactionId, applied, now);
    }

    public Long getId() {
        return id;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public EntryDirection getDirection() {
        return direction;
    }

    /** The amount in the given currency (entries store no currency; their transaction does). */
    public Money getAmount(String currency) {
        return Money.of(amount, currency);
    }

    public Money getBalanceAfter(String currency) {
        return Money.of(balanceAfter, currency);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

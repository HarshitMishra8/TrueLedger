package com.trueledger.account.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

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

import com.trueledger.common.money.Money;

/**
 * An account in the ledger (customer or system).
 *
 * <p>Always valid: there are no setters, and the only way to create one is a factory
 * method that enforces the rules. The JPA annotations are the one compromise against
 * "pure Java domain"; all behaviour here is plain Java and unit-testable without Spring.
 *
 * <p>{@code balance} is a CACHED value in the account's normal-side terms, in paise.
 * The ledger entries are the source of truth; the balance is changed only by the ledger
 * engine (M4/M5), under a row lock, in the same transaction as the entries.
 */
@Entity
@Table(name = "accounts")
public class Account {

    /** v1 is single-currency. The column already supports others (see V1). */
    public static final String SUPPORTED_CURRENCY = "INR";

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // time-ordered, same as the DB default
    private UUID id;

    /**
     * NULL for system accounts (SYSTEM_CASH). Customer accounts opened before M10 (dev data)
     * also have NULL: only ADMIN can reach those. Never changes after opening.
     */
    @Column(name = "owner_user_id", updatable = false)
    private UUID ownerUserId;

    /**
     * Plain String, not {@link AccountNumber}: system accounts use names like "SYSTEM_CASH"
     * that are not in the customer TL... format.
     */
    @Column(name = "account_number", nullable = false, updatable = false, length = 34)
    private String accountNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, updatable = false, length = 16)
    private AccountType type;

    // The column is CHAR(3); without this Hibernate expects VARCHAR and schema validation fails.
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private AccountStatus status;

    @Column(name = "overdraft_allowed", nullable = false)
    private boolean overdraftAllowed;

    @Column(name = "balance", nullable = false)
    private long balance;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** For JPA only. Hibernate uses it to build objects from rows; application code cannot. */
    protected Account() {
    }

    private Account(UUID ownerUserId, AccountNumber accountNumber, AccountType type, String currency, Instant now) {
        this.ownerUserId = ownerUserId;
        this.accountNumber = accountNumber.value();
        this.type = type;
        this.currency = currency;
        this.status = AccountStatus.ACTIVE;
        this.overdraftAllowed = false;
        this.balance = 0L;
        // PostgreSQL TIMESTAMPTZ stores microseconds. Truncating here means the value we
        // return from POST is exactly what a later GET reads back from the database.
        Instant stored = now.truncatedTo(ChronoUnit.MICROS);
        this.createdAt = stored;
        this.updatedAt = stored;
    }

    /**
     * Opens a new customer account: LIABILITY (the bank owes the customer), ACTIVE,
     * zero balance, overdraft not allowed, owned by {@code ownerUserId} (never changes).
     *
     * @throws UnsupportedCurrencyException if the currency is not INR
     */
    public static Account openCustomerAccount(UUID ownerUserId, AccountNumber accountNumber, String currency,
            Instant now) {
        Objects.requireNonNull(ownerUserId, "ownerUserId"); // customer accounts always have an owner
        Objects.requireNonNull(accountNumber, "accountNumber");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(now, "now");
        if (!SUPPORTED_CURRENCY.equals(currency)) {
            throw new UnsupportedCurrencyException(currency);
        }
        return new Account(ownerUserId, accountNumber, AccountType.LIABILITY, currency, now);
    }

    // ------------------------------------------------------------------ balance changes
    //
    // The ONLY way a balance changes. Called by the ledger engine, never by API code, and
    // always in the same DB transaction that inserts the matching ledger entry.

    /**
     * Applies a DEBIT entry. Increases debit-normal accounts (ASSET, EXPENSE) and decreases
     * credit-normal ones (LIABILITY, EQUITY, REVENUE).
     *
     * @return the balance after the entry (stored as the entry's {@code balance_after})
     * @throws InsufficientFundsException if a non-overdraft account would go below zero
     */
    public Money debit(Money amount, Instant now) {
        return applyEntry(amount, type.isDebitNormal(), now);
    }

    /**
     * Applies a CREDIT entry. Increases credit-normal accounts (e.g. a customer's LIABILITY
     * account on deposit) and decreases debit-normal ones (e.g. SYSTEM_CASH on withdrawal).
     *
     * @return the balance after the entry
     * @throws InsufficientFundsException if a non-overdraft account would go below zero
     */
    public Money credit(Money amount, Instant now) {
        return applyEntry(amount, !type.isDebitNormal(), now);
    }

    private Money applyEntry(Money amount, boolean increases, Instant now) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(now, "now");
        if (!amount.isPositive()) {
            // Direction carries the sign; a negative "debit" would secretly be a credit.
            throw new IllegalArgumentException("Entry amount must be positive: " + amount);
        }
        if (!currency.equals(amount.currency())) {
            throw new IllegalArgumentException("Currency mismatch: account " + currency + ", entry " + amount.currency());
        }
        Money current = getBalance();
        Money next = increases ? current.plus(amount) : current.minus(amount); // exact; throws on overflow
        // Same rule as the DB CHECK ck_accounts_no_overdraft, checked here first so the
        // client gets a clear 422 instead of a constraint violation at flush time.
        if (!overdraftAllowed && next.isNegative()) {
            throw new InsufficientFundsException(id);
        }
        this.balance = next.minorUnits();
        this.updatedAt = now.truncatedTo(ChronoUnit.MICROS);
        return next;
    }

    // ------------------------------------------------------------------ getters

    public UUID getId() {
        return id;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public String getAccountNumber() {
        return accountNumber;
    }

    public AccountType getType() {
        return type;
    }

    public String getCurrency() {
        return currency;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public boolean isOverdraftAllowed() {
        return overdraftAllowed;
    }

    /** Cached balance in the account's normal-side terms (positive = the usual state). */
    public Money getBalance() {
        return Money.of(balance, currency);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

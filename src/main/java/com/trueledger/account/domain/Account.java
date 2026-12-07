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

    /** NULL for system accounts. Also NULL for customer accounts until M10 adds authentication. */
    @Column(name = "owner_user_id")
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

    private Account(AccountNumber accountNumber, AccountType type, String currency, Instant now) {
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
     * zero balance, overdraft not allowed.
     *
     * @throws UnsupportedCurrencyException if the currency is not INR
     */
    public static Account openCustomerAccount(AccountNumber accountNumber, String currency, Instant now) {
        Objects.requireNonNull(accountNumber, "accountNumber");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(now, "now");
        if (!SUPPORTED_CURRENCY.equals(currency)) {
            throw new UnsupportedCurrencyException(currency);
        }
        return new Account(accountNumber, AccountType.LIABILITY, currency, now);
    }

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

    /** Cached balance in paise, in the account's normal-side terms. */
    public long getBalance() {
        return balance;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

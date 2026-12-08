package com.trueledger.ledger.domain;

import java.util.Objects;
import java.util.UUID;

import com.trueledger.common.money.Money;

/**
 * One line of a transaction BEFORE it is written: "DEBIT account X by amount Y".
 * The ledger engine turns a balanced set of postings into persisted entries.
 *
 * @param amount strictly positive; the direction carries the sign
 */
public record Posting(UUID accountId, EntryDirection direction, Money amount) {

    public Posting {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new LedgerInvariantViolationException("Posting amount must be positive, got " + amount);
        }
    }

    public static Posting debit(UUID accountId, Money amount) {
        return new Posting(accountId, EntryDirection.DEBIT, amount);
    }

    public static Posting credit(UUID accountId, Money amount) {
        return new Posting(accountId, EntryDirection.CREDIT, amount);
    }
}

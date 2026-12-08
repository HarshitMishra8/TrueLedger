package com.trueledger.ledger.repository;

import java.time.Instant;
import java.util.UUID;

import com.trueledger.ledger.domain.EntryDirection;
import com.trueledger.ledger.domain.TransactionType;

/**
 * One row of an account statement: an entry joined with its transaction header.
 * A read-only projection filled directly by a JPQL constructor expression (no entities).
 *
 * @param amount       paise, always positive
 * @param balanceAfter paise, the account's balance right after this entry
 */
public record StatementLine(
        Long entryId,
        UUID transactionId,
        TransactionType type,
        EntryDirection direction,
        long amount,
        long balanceAfter,
        String description,
        Instant createdAt) {
}

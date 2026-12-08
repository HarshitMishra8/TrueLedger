package com.trueledger.ledger.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.trueledger.ledger.domain.LedgerEntry;

/** Insert and read only (see {@link LedgerTransactionRepository}). */
public interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

    LedgerEntry save(LedgerEntry entry);

    /** All lines of one transaction, in insertion order. Uses ix_ledger_entries_transaction_id. */
    List<LedgerEntry> findByTransactionIdOrderByIdAsc(UUID transactionId);

    /**
     * Keyset pagination over one account's entries, newest first.
     *
     * <p>{@code before} is the cursor: the smallest entry id of the previous page (null for
     * the first page). The {@code (account_id, id)} index (V1) lets PostgreSQL jump straight
     * to the cursor, so page 1 and page 1,000 cost the same; OFFSET would scan and discard.
     */
    @Query("""
            SELECT new com.trueledger.ledger.repository.StatementLine(
                       e.id, e.transactionId, t.type, e.direction, e.amount, e.balanceAfter, t.description, e.createdAt)
              FROM LedgerEntry e
              JOIN LedgerTransaction t ON t.id = e.transactionId
             WHERE e.accountId = :accountId
               AND (:before IS NULL OR e.id < :before)
             ORDER BY e.id DESC""")
    List<StatementLine> findStatement(@Param("accountId") UUID accountId, @Param("before") Long before, Limit limit);
}

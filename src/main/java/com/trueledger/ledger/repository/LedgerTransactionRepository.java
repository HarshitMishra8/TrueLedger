package com.trueledger.ledger.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.repository.Repository;

import com.trueledger.ledger.domain.LedgerTransaction;

/**
 * Insert and read only. There is intentionally no delete or update method: the ledger is
 * append-only (and the app DB role could not run them anyway, see V3).
 */
public interface LedgerTransactionRepository extends Repository<LedgerTransaction, UUID> {

    LedgerTransaction save(LedgerTransaction transaction);

    Optional<LedgerTransaction> findById(UUID id);

    /** Has this transaction been reversed? Backed by the unique index on reverses_transaction_id. */
    boolean existsByReversesTransactionId(UUID reversesTransactionId);
}

package com.trueledger.account.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.trueledger.account.domain.Account;

/**
 * Data access for accounts.
 *
 * <p>Extends the empty marker {@link Repository}, not {@code JpaRepository}, on purpose:
 * we expose only the operations TrueLedger needs. There is no delete method at all,
 * because accounts are closed, never removed (ledger entries reference them, and the
 * app DB role has no DELETE grant on accounts either).
 */
public interface AccountRepository extends Repository<Account, UUID> {

    Account save(Account account);

    Optional<Account> findById(UUID id);

    /** Draws the next value from {@code account_number_seq} (V5). Atomic; gaps are possible. */
    @Query(value = "SELECT nextval('account_number_seq')", nativeQuery = true)
    long nextAccountNumberSequence();
}

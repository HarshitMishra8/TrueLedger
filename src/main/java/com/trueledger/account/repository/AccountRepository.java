package com.trueledger.account.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.trueledger.account.domain.Account;

import jakarta.persistence.LockModeType;

/**
 * Data access for accounts.
 *
 * <p>Extends the empty marker {@link Repository}, not {@code JpaRepository}, on purpose:
 * we expose only the operations TrueLedger needs. There is no delete method at all,
 * because accounts are closed, never removed (ledger entries reference them, and the
 * app DB role has no DELETE grant on accounts either).
 *
 * <p>There is deliberately no "load several accounts without a lock" method: money movement
 * must use {@link #lockAllByIdIn}.
 */
public interface AccountRepository extends Repository<Account, UUID> {

    Account save(Account account);

    /** Plain read (no lock). For display only, never as input to a balance change. */
    Optional<Account> findById(UUID id);

    /**
     * Only the id, never the entity. Loading the SYSTEM_CASH entity unlocked and then
     * locking it later in the same transaction would give us Hibernate's cached copy with
     * a stale balance (the persistence context returns the instance it already holds).
     */
    @Query("SELECT a.id FROM Account a WHERE a.accountNumber = :accountNumber")
    Optional<UUID> findIdByAccountNumber(@Param("accountNumber") String accountNumber);

    /**
     * Loads AND write-locks several accounts in ONE statement:
     * {@code SELECT ... FROM accounts WHERE id IN (...) ORDER BY id FOR [NO KEY] UPDATE}.
     *
     * <p>The ORDER BY makes PostgreSQL acquire the row locks in one global order (by UUID as
     * PostgreSQL compares it), so two transactions touching the same accounts can never wait
     * on each other in a cycle (no A->B / B->A deadlock). The order is decided by the
     * database, NOT in Java: {@code UUID.compareTo} compares signed longs and can disagree
     * with PostgreSQL's ordering.
     *
     * <p>A second transaction asking for a locked row waits until the first commits, then
     * reads the committed (new) balance. Must run inside a transaction; locks are held until
     * COMMIT/ROLLBACK.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id IN :ids ORDER BY a.id")
    List<Account> lockAllByIdIn(@Param("ids") Collection<UUID> ids);

    /** Draws the next value from {@code account_number_seq} (V5). Atomic; gaps are possible. */
    @Query(value = "SELECT nextval('account_number_seq')", nativeQuery = true)
    long nextAccountNumberSequence();

    /** Does the user own at least one of these accounts? (transaction visibility for customers) */
    boolean existsByIdInAndOwnerUserId(java.util.Collection<UUID> ids, UUID ownerUserId);
}

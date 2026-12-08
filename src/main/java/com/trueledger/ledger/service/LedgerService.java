package com.trueledger.ledger.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.account.domain.Account;
import com.trueledger.ledger.domain.AppliedPosting;
import com.trueledger.ledger.domain.LedgerEngine;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.repository.LedgerEntryRepository;
import com.trueledger.ledger.repository.LedgerTransactionRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;

/**
 * The single way money moves in TrueLedger: validates postings with {@link LedgerEngine},
 * updates the cached balances and writes the transaction header and its entries.
 *
 * <p>{@code Propagation.MANDATORY}: it must run INSIDE the caller's transaction (e.g. the
 * deposit service, which also locks the accounts and, from M7, stores the idempotency
 * record). Calling it without a transaction throws {@code IllegalTransactionStateException}
 * instead of silently opening a separate one, which would make the caller's locks useless.
 *
 * <p>What happens in that one DB transaction:
 * <ol>
 *   <li>engine validates and applies the postings to the (managed) Account entities;</li>
 *   <li>INSERT ledger_transactions, then INSERT each ledger_entries row;</li>
 *   <li>at flush, Hibernate sends UPDATE accounts SET balance = ... (dirty checking);</li>
 *   <li>at COMMIT, the V2 deferred trigger re-checks: at least 2 entries, debits = credits.</li>
 * </ol>
 * Any exception rolls the whole thing back: no header, no entries, no balance change.
 */
@Service
public class LedgerService {

    private final LedgerEngine engine = new LedgerEngine();
    private final LedgerTransactionRepository transactions;
    private final LedgerEntryRepository entries;
    private final Clock clock;

    /** Shared, transaction-aware proxy: always talks to the current transaction's EntityManager. */
    @PersistenceContext
    private EntityManager entityManager;

    public LedgerService(LedgerTransactionRepository transactions, LedgerEntryRepository entries, Clock clock) {
        this.transactions = transactions;
        this.entries = entries;
        this.clock = clock;
    }

    /**
     * Records one balanced transaction.
     *
     * @param accounts every account named in the postings, as managed entities loaded AND
     *                 write-locked in the current transaction (use AccountLocker). Enforced:
     *                 an unlocked account is refused, because its balance could be stale.
     * @throws com.trueledger.ledger.domain.LedgerInvariantViolationException on a broken rule (a bug: 500)
     * @throws com.trueledger.account.domain.InsufficientFundsException      if an account would go below zero (422)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PostedTransaction post(PostingRequest request, Collection<Account> accounts) {
        requireWriteLocked(accounts);
        Instant now = clock.instant();
        Map<UUID, Account> byId = accounts.stream().collect(Collectors.toMap(Account::getId, Function.identity()));

        // 1. Validate everything and update balances in memory. Nothing is written if this throws.
        List<AppliedPosting> applied = engine.apply(request.postings(), byId, now);
        String currency = applied.getFirst().posting().amount().currency();

        // 2. Header first: the entries' foreign key points at it.
        LedgerTransaction txn = transactions.save(LedgerTransaction.create(
                request.type(), currency, request.reversesTransactionId(),
                request.idempotencyKey(), request.initiatedBy(), request.description(), now));

        // 3. One entry per posting, carrying balance_after.
        List<LedgerEntry> saved = applied.stream()
                .map(ap -> entries.save(LedgerEntry.of(txn.getId(), ap, now)))
                .toList();

        return new PostedTransaction(txn, saved);
    }

    /**
     * Turns "the caller must lock" from a comment into a check. JPA tracks the lock mode of
     * every managed entity; anything weaker than PESSIMISTIC_WRITE means the balance we are
     * about to change may already be outdated (lost update). A programming error: 500.
     */
    private void requireWriteLocked(Collection<Account> accounts) {
        for (Account account : accounts) {
            if (!entityManager.contains(account)) {
                throw new IllegalStateException("Account " + account.getId() + " is not managed by this transaction");
            }
            LockModeType mode = entityManager.getLockMode(account);
            if (mode != LockModeType.PESSIMISTIC_WRITE) {
                throw new IllegalStateException("Account " + account.getId() + " is not write-locked (lock mode " + mode
                        + "); lock accounts with AccountLocker before posting");
            }
        }
    }
}

package com.trueledger.transfer.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountAccess;
import com.trueledger.account.domain.SystemAccounts;
import com.trueledger.account.repository.AccountRepository;
import com.trueledger.common.money.Money;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.service.LedgerService;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.ledger.service.PostingRequest;
import com.trueledger.transfer.domain.MoneyMovementRules;
import com.trueledger.transfer.lock.AccountLocker;

/**
 * Deposits, withdrawals and transfers: the transaction boundary for customer money movement.
 *
 * <p>Each public method is ONE database transaction:
 * <ol>
 *   <li>validate input cheaply (amount format and limit, same-account check);</li>
 *   <li>load every involved account in one query ({@link #loadAccounts});</li>
 *   <li>check eligibility and status;</li>
 *   <li>post through {@link LedgerService} (double-entry rules, overdraft check, inserts);</li>
 *   <li>COMMIT (the DB re-checks balance and overdraft constraints).</li>
 * </ol>
 * Any exception rolls everything back.
 *
 * <p><b>Concurrency (M6):</b> every involved account, SYSTEM_CASH included, is write-locked
 * in one ordered query by {@link AccountLocker} BEFORE its balance is read. A concurrent
 * request for the same account waits, then sees the committed balance, so the funds check
 * cannot be fooled and no update is lost. Opposing transfers lock in the same order, so they
 * cannot deadlock.
 *
 * <p><b>Authorization (M10):</b> the caller must own the account money leaves from (or, for a
 * deposit, goes to), unless ADMIN/SYSTEM; otherwise 404. Checked right after locking: loading
 * the account earlier, unlocked, would bring back the stale-read trap (M6). The owner never
 * changes, so checking it under the lock is just as correct.
 *
 * <p><b>Idempotency (M7):</b> called through IdempotencyService, which opens the transaction
 * these methods join (REQUIRED), so the idempotency record and the posting commit together.
 */
@Service
public class MoneyMovementService {

    private final AccountRepository accounts;
    private final AccountLocker locker;
    private final LedgerService ledger;

    public MoneyMovementService(AccountRepository accounts, AccountLocker locker, LedgerService ledger) {
        this.accounts = accounts;
        this.locker = locker;
        this.ledger = ledger;
    }

    /** Deposit ₹X to A: DEBIT SYSTEM_CASH X (cash in), CREDIT A X (bank owes A more). */
    @Transactional
    public PostedTransaction deposit(UUID accountId, String amountText, String description, RequestMeta meta) {
        Money amount = MoneyMovementRules.parseAmount(amountText);
        UUID cashId = systemCashId();
        Map<UUID, Account> loaded = loadAccounts(List.of(cashId, accountId));
        AccountAccess.requireAccessible(loaded.get(accountId), meta.actor());
        MoneyMovementRules.requireUsableCustomerAccount(loaded.get(accountId));

        return ledger.post(request(TransactionType.DEPOSIT, description, meta,
                Posting.debit(cashId, amount),
                Posting.credit(accountId, amount)), loaded.values());
    }

    /** Withdraw ₹X from A: DEBIT A X (bank owes A less), CREDIT SYSTEM_CASH X (cash out). */
    @Transactional
    public PostedTransaction withdraw(UUID accountId, String amountText, String description, RequestMeta meta) {
        Money amount = MoneyMovementRules.parseAmount(amountText);
        UUID cashId = systemCashId();
        Map<UUID, Account> loaded = loadAccounts(List.of(cashId, accountId));
        AccountAccess.requireAccessible(loaded.get(accountId), meta.actor());
        MoneyMovementRules.requireUsableCustomerAccount(loaded.get(accountId));

        return ledger.post(request(TransactionType.WITHDRAWAL, description, meta,
                Posting.debit(accountId, amount),
                Posting.credit(cashId, amount)), loaded.values());
    }

    /** Transfer ₹X from A to B: DEBIT A X, CREDIT B X. */
    @Transactional
    public PostedTransaction transfer(UUID fromAccountId, UUID toAccountId, String amountText, String description,
            RequestMeta meta) {
        Money amount = MoneyMovementRules.parseAmount(amountText);
        MoneyMovementRules.requireDifferentAccounts(fromAccountId, toAccountId);
        Map<UUID, Account> loaded = loadAccounts(List.of(fromAccountId, toAccountId));
        // Only the SOURCE must be yours; you may send money to any active customer account.
        AccountAccess.requireAccessible(loaded.get(fromAccountId), meta.actor());
        MoneyMovementRules.requireUsableCustomerAccount(loaded.get(fromAccountId));
        MoneyMovementRules.requireUsableCustomerAccount(loaded.get(toAccountId));

        return ledger.post(request(TransactionType.TRANSFER, description, meta,
                Posting.debit(fromAccountId, amount),
                Posting.credit(toAccountId, amount)), loaded.values());
    }

    private static PostingRequest request(TransactionType type, String description, RequestMeta meta, Posting... postings) {
        return new PostingRequest(type, List.of(postings), description, null, meta.idempotencyKey(), meta.initiatedBy());
    }

    /** Locks every involved account (one ordered query) and returns them; 404 if any is missing. */
    private Map<UUID, Account> loadAccounts(List<UUID> ids) {
        return locker.lockAll(ids);
    }

    private UUID systemCashId() {
        // Only the id: loading the entity here, unlocked, would hand the locker a stale copy.
        return accounts.findIdByAccountNumber(SystemAccounts.CASH)
                .orElseThrow(() -> new IllegalStateException("System account " + SystemAccounts.CASH + " is missing"));
    }
}

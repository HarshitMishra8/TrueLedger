package com.trueledger.account.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountAccess;
import com.trueledger.account.domain.AccountNotFoundException;
import com.trueledger.common.user.Actor;
import com.trueledger.account.domain.AccountNumber;
import com.trueledger.account.repository.AccountRepository;

/**
 * Application service for accounts: the transaction boundary.
 *
 * <p>Business rules live in the domain ({@link Account}, {@link AccountNumber}); this class
 * orchestrates them and decides what happens inside one database transaction.
 */
@Service
public class AccountService {

    private final AccountRepository accounts;
    private final Clock clock;

    public AccountService(AccountRepository accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    /**
     * Opens a new customer account (LIABILITY, ACTIVE, zero balance, no overdraft).
     *
     * <p>Sequence value and INSERT happen in one transaction. If the INSERT fails, the
     * transaction rolls back, but the sequence value is not reused (sequences are
     * non-transactional), which only leaves a harmless gap in account numbers.
     *
     * @throws com.trueledger.account.domain.UnsupportedCurrencyException if currency is not INR
     */
    @Transactional
    public Account openCustomerAccount(UUID ownerUserId, String currency) {
        AccountNumber number = AccountNumber.fromSequence(accounts.nextAccountNumberSequence());
        Account account = Account.openCustomerAccount(ownerUserId, number, currency, clock.instant());
        return accounts.save(account);
    }

    /**
     * Loads an account (used for both the account view and its balance).
     *
     * <p>Plain read, no lock: the balance returned is the last committed value (READ COMMITTED).
     * Someone else's account is reported as not found (see {@link AccountAccess}).
     */
    @Transactional(readOnly = true)
    public Account getAccount(UUID accountId, Actor actor) {
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        return AccountAccess.requireAccessible(account, actor);
    }
}

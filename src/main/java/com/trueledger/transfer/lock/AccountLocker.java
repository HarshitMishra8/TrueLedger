package com.trueledger.transfer.lock;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountNotFoundException;
import com.trueledger.account.repository.AccountRepository;

/**
 * The single entry point for locking accounts before moving money.
 *
 * <p>Rules it encodes:
 * <ul>
 *   <li>All involved accounts are locked in ONE query, in the database's id order
 *       (see {@link AccountRepository#lockAllByIdIn}): no deadlocks between opposing transfers.</li>
 *   <li>It must be the FIRST load of those accounts in the transaction, so the balances it
 *       returns are read after the lock (never a stale cached copy).</li>
 *   <li>{@code MANDATORY}: a lock outside a transaction would be released immediately and
 *       protect nothing, so calling it without one throws.</li>
 * </ul>
 */
@Component
public class AccountLocker {

    private final AccountRepository accounts;

    public AccountLocker(AccountRepository accounts) {
        this.accounts = accounts;
    }

    /**
     * Locks the given accounts until the current transaction ends.
     *
     * @return the locked accounts by id
     * @throws AccountNotFoundException for the first requested id that does not exist
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Account> lockAll(Collection<UUID> ids) {
        Set<UUID> wanted = new LinkedHashSet<>(ids);
        Map<UUID, Account> locked = new LinkedHashMap<>();
        for (Account a : accounts.lockAllByIdIn(wanted)) {
            locked.put(a.getId(), a);
        }
        for (UUID id : wanted) {
            if (!locked.containsKey(id)) {
                throw new AccountNotFoundException(id);
            }
        }
        return locked;
    }
}

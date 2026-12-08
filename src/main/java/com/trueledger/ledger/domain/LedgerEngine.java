package com.trueledger.ledger.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.trueledger.account.domain.Account;
import com.trueledger.common.money.Money;

/**
 * The double-entry rules, in pure Java (no Spring, no database).
 *
 * <p>Every money movement passes through {@link #apply}. It first validates the whole set
 * of postings, and only then changes balances:
 * <ol>
 *   <li>at least 2 postings;</li>
 *   <li>one currency for all postings;</li>
 *   <li>each account at most once (keeps balance_after unambiguous, forbids A→A);</li>
 *   <li>sum of DEBIT amounts = sum of CREDIT amounts (exact, overflow-checked);</li>
 *   <li>every account was supplied and uses the posting currency.</li>
 * </ol>
 * Structural violations throw {@link LedgerInvariantViolationException} before any account
 * is touched. A business violation (insufficient funds) is detected while applying, so
 * the caller's transaction MUST roll back on any exception; {@code @Transactional} does that.
 *
 * <p>The database enforces rules 1 and 4 again at COMMIT (V2 deferred trigger): defence in depth.
 *
 * <p>Stateless and thread-safe.
 */
public class LedgerEngine {

    /**
     * Validates the postings and applies them to the accounts, in order.
     *
     * @param accounts the involved accounts by id. Must be managed entities loaded in the
     *                 current transaction (and, from M6, locked with SELECT ... FOR UPDATE).
     * @return one {@link AppliedPosting} per posting, same order, with balance_after
     */
    public List<AppliedPosting> apply(List<Posting> postings, Map<UUID, Account> accounts, Instant now) {
        Objects.requireNonNull(accounts, "accounts");
        Objects.requireNonNull(now, "now");
        validate(postings);
        for (Posting p : postings) {
            Account account = accounts.get(p.accountId());
            if (account == null) {
                throw new LedgerInvariantViolationException("Account " + p.accountId() + " was not supplied");
            }
            if (!account.getCurrency().equals(p.amount().currency())) {
                throw new LedgerInvariantViolationException("Account " + p.accountId() + " is "
                        + account.getCurrency() + " but the posting is " + p.amount().currency());
            }
        }

        // All structural checks passed. Now change balances.
        List<AppliedPosting> applied = new ArrayList<>(postings.size());
        for (Posting p : postings) {
            Account account = accounts.get(p.accountId());
            Money balanceAfter = switch (p.direction()) {
                case DEBIT -> account.debit(p.amount(), now);
                case CREDIT -> account.credit(p.amount(), now);
            };
            applied.add(new AppliedPosting(p, balanceAfter));
        }
        return List.copyOf(applied);
    }

    /**
     * Checks the rules that do not need the accounts (1 to 4).
     *
     * @return the common currency of the postings
     */
    public String validate(List<Posting> postings) {
        if (postings == null || postings.size() < 2) {
            throw new LedgerInvariantViolationException("A transaction needs at least 2 postings, got "
                    + (postings == null ? 0 : postings.size()));
        }
        String currency = postings.getFirst().amount().currency();
        Money debits = Money.zero(currency);
        Money credits = Money.zero(currency);
        Set<UUID> seen = new HashSet<>();

        for (Posting p : postings) {
            Objects.requireNonNull(p, "posting");
            if (!currency.equals(p.amount().currency())) {
                throw new LedgerInvariantViolationException("Mixed currencies: " + currency + " and " + p.amount().currency());
            }
            if (!seen.add(p.accountId())) {
                throw new LedgerInvariantViolationException("Account " + p.accountId() + " appears more than once");
            }
            switch (p.direction()) {
                case DEBIT -> debits = debits.plus(p.amount());
                case CREDIT -> credits = credits.plus(p.amount());
            }
        }
        if (!debits.equals(credits)) {
            throw new LedgerInvariantViolationException("Unbalanced postings: debits " + debits + ", credits " + credits);
        }
        return currency;
    }
}

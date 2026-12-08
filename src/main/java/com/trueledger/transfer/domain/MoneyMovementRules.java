package com.trueledger.transfer.domain;

import java.util.UUID;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountStatus;
import com.trueledger.account.domain.AccountType;
import com.trueledger.common.money.Money;

/**
 * Business rules for customer-initiated money movement (deposit, withdrawal, transfer).
 * Pure Java: no Spring, no database, so they are unit-tested directly.
 *
 * <p>The double-entry rules themselves live in the LedgerEngine; these are the rules about
 * WHO may move HOW MUCH, checked before anything is posted.
 */
public final class MoneyMovementRules {

    /** v1 is single-currency. */
    public static final String CURRENCY = Account.SUPPORTED_CURRENCY;

    /**
     * Per-transaction maximum: ₹10,00,000.00. A business limit (fraud/error blast radius),
     * which also keeps every balance far below the long overflow boundary.
     */
    public static final Money MAX_AMOUNT = Money.of(100_000_000L, CURRENCY);

    private MoneyMovementRules() {
    }

    /**
     * Parses and limits a client amount.
     *
     * @throws com.trueledger.common.money.InvalidAmountException 400, bad format/zero/negative/>2 decimals
     * @throws MoneyMovementRejectedException                      422, above {@link #MAX_AMOUNT}
     */
    public static Money parseAmount(String amount) {
        Money parsed = Money.parsePositive(amount, CURRENCY);
        if (parsed.compareTo(MAX_AMOUNT) > 0) {
            throw MoneyMovementRejectedException.amountLimitExceeded(MAX_AMOUNT);
        }
        return parsed;
    }

    /** A transfer to the same account would be a no-op at best; reject it explicitly. */
    public static void requireDifferentAccounts(UUID from, UUID to) {
        if (from.equals(to)) {
            throw MoneyMovementRejectedException.sameAccount();
        }
    }

    /**
     * Only ACTIVE customer accounts can send or receive money through the API.
     * System accounts (SYSTEM_CASH is an ASSET) are only ever the counter-entry, never a target.
     */
    public static void requireUsableCustomerAccount(Account account) {
        if (account.getType() != AccountType.LIABILITY) {
            throw MoneyMovementRejectedException.accountNotEligible(account.getId());
        }
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw MoneyMovementRejectedException.accountNotActive(account.getId());
        }
    }
}

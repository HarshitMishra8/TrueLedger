package com.trueledger.ledger.domain;

import com.trueledger.common.money.Money;

/**
 * A posting after the engine applied it to its account: the line plus the account's
 * balance right after it (stored as {@code ledger_entries.balance_after}).
 */
public record AppliedPosting(Posting posting, Money balanceAfter) {
}

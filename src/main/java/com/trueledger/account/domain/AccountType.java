package com.trueledger.account.domain;

/**
 * Accounting type of an account. Decides which side (debit or credit) increases its balance.
 *
 * <ul>
 *   <li>Debit-normal (a DEBIT increases the balance): ASSET, EXPENSE.</li>
 *   <li>Credit-normal (a CREDIT increases the balance): LIABILITY, EQUITY, REVENUE.</li>
 * </ul>
 *
 * Customer accounts are LIABILITY: the money in them is owed by the bank to the customer.
 * SYSTEM_CASH is an ASSET: it is the bank's own cash.
 */
public enum AccountType {
    ASSET(true),
    LIABILITY(false),
    EQUITY(false),
    REVENUE(false),
    EXPENSE(true);

    private final boolean debitNormal;

    AccountType(boolean debitNormal) {
        this.debitNormal = debitNormal;
    }

    /** True if a DEBIT entry increases this account's balance. Used by the ledger engine (M4). */
    public boolean isDebitNormal() {
        return debitNormal;
    }
}

package com.trueledger.ledger.domain;

/**
 * Side of a ledger entry. The amount is always positive; the direction carries the meaning.
 * Whether a DEBIT increases or decreases a balance depends on the account's type
 * (see {@code AccountType.isDebitNormal()}).
 */
public enum EntryDirection {
    DEBIT,
    CREDIT
}

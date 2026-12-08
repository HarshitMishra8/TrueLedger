package com.trueledger.ledger.domain;

/**
 * A set of postings breaks a double-entry rule (unbalanced, fewer than 2 lines, mixed
 * currencies, ...).
 *
 * <p>Deliberately NOT an {@code ApiException}: clients never build postings, our services
 * do. If this is thrown, TrueLedger has a bug, so it is logged and returned as a generic
 * 500 INTERNAL_ERROR, and the surrounding DB transaction rolls back.
 */
public class LedgerInvariantViolationException extends RuntimeException {

    public LedgerInvariantViolationException(String message) {
        super(message);
    }
}

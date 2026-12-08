package com.trueledger.ledger.domain;

/**
 * The business event a ledger transaction records. Matches ck_ledger_transactions_type (V1).
 *
 * <ul>
 *   <li>DEPOSIT ₹X to A: DEBIT SYSTEM_CASH X, CREDIT A X</li>
 *   <li>WITHDRAWAL ₹X from A: DEBIT A X, CREDIT SYSTEM_CASH X</li>
 *   <li>TRANSFER ₹X A to B: DEBIT A X, CREDIT B X</li>
 *   <li>REVERSAL: mirrors the entries of the transaction it reverses (M8)</li>
 * </ul>
 */
public enum TransactionType {
    DEPOSIT,
    WITHDRAWAL,
    TRANSFER,
    REVERSAL
}

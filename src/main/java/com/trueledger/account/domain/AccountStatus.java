package com.trueledger.account.domain;

/**
 * Lifecycle of an account. Accounts are never deleted (ledger entries reference them),
 * only moved to CLOSED.
 *
 * <ul>
 *   <li>ACTIVE: can send and receive money.</li>
 *   <li>FROZEN: temporarily blocked (e.g. suspected fraud); balance is kept.</li>
 *   <li>CLOSED: permanently retired.</li>
 * </ul>
 *
 * M3 only creates ACTIVE accounts; status changes arrive with the money-movement rules (M5).
 */
public enum AccountStatus {
    ACTIVE,
    FROZEN,
    CLOSED
}

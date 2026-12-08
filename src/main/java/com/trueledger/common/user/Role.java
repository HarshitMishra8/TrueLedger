package com.trueledger.common.user;

/**
 * What an actor may do.
 * <ul>
 *   <li>CUSTOMER: own accounts only.</li>
 *   <li>ADMIN: any account, reversals, reconciliation.</li>
 *   <li>SYSTEM: trusted in-process code (scheduled jobs, tests). Never stored: users.role only
 *       allows CUSTOMER/ADMIN (ck_users_role), so no login can ever carry it.</li>
 * </ul>
 */
public enum Role {
    CUSTOMER,
    ADMIN,
    SYSTEM
}

package com.trueledger.account.domain;

import com.trueledger.common.user.Actor;

/**
 * The one ownership rule for accounts: owner or privileged (ADMIN/SYSTEM).
 *
 * <p>A denied account is reported as NOT FOUND (404), exactly like a missing one. A 403 would
 * confirm "this account exists, it is just not yours", which lets an attacker enumerate valid
 * account ids. (403 is used only for role checks on whole endpoints.)
 */
public final class AccountAccess {

    private AccountAccess() {
    }

    public static Account requireAccessible(Account account, Actor actor) {
        if (!actor.canAccess(account.getOwnerUserId())) {
            throw new AccountNotFoundException(account.getId());
        }
        return account;
    }
}

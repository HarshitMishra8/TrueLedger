package com.trueledger.account.domain;

import java.util.UUID;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/**
 * Applying an entry would take a non-overdraft account below zero. Returned as
 * 422 {@code INSUFFICIENT_FUNDS}. The message deliberately does not reveal the balance.
 */
public class InsufficientFundsException extends ApiException {

    private final UUID accountId;

    public InsufficientFundsException(UUID accountId) {
        super(ErrorCode.INSUFFICIENT_FUNDS, "Account " + accountId + " has insufficient funds for this operation");
        this.accountId = accountId;
    }

    public UUID accountId() {
        return accountId;
    }
}

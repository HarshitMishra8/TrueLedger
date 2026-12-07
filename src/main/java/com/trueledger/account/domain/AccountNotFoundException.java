package com.trueledger.account.domain;

import java.util.UUID;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/** No account with the given id exists. Returned as 404 {@code ACCOUNT_NOT_FOUND}. */
public class AccountNotFoundException extends ApiException {

    public AccountNotFoundException(UUID accountId) {
        super(ErrorCode.ACCOUNT_NOT_FOUND, "Account " + accountId + " was not found");
    }
}

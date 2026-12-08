package com.trueledger.ledger.domain;

import java.util.UUID;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/** No ledger transaction with the given id. 404 {@code TRANSACTION_NOT_FOUND}. */
public class TransactionNotFoundException extends ApiException {

    public TransactionNotFoundException(UUID transactionId) {
        super(ErrorCode.TRANSACTION_NOT_FOUND, "Transaction " + transactionId + " was not found");
    }
}

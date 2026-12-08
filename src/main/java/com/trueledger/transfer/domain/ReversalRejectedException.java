package com.trueledger.transfer.domain;

import java.util.UUID;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/** A reversal that cannot be performed. */
public class ReversalRejectedException extends ApiException {

    private ReversalRejectedException(ErrorCode code, String detail) {
        super(code, detail);
    }

    /** 409: already reversed once; a second reversal would return the money twice. */
    public static ReversalRejectedException alreadyReversed(UUID transactionId) {
        return new ReversalRejectedException(ErrorCode.TRANSACTION_ALREADY_REVERSED,
                "Transaction " + transactionId + " has already been reversed");
    }

    /** 422: a REVERSAL itself cannot be reversed; post a new transaction instead. */
    public static ReversalRejectedException notReversible(UUID transactionId) {
        return new ReversalRejectedException(ErrorCode.TRANSACTION_NOT_REVERSIBLE,
                "Transaction " + transactionId + " is a reversal and cannot be reversed");
    }
}

package com.trueledger.common.money;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/** A client-supplied amount is not acceptable (format, scale, zero/negative, too large). 400. */
public class InvalidAmountException extends ApiException {

    public InvalidAmountException(String detail) {
        super(ErrorCode.INVALID_AMOUNT, detail);
    }
}

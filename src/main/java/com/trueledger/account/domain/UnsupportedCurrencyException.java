package com.trueledger.account.domain;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/**
 * A well-formed ISO-4217 code that TrueLedger does not support (v1 supports INR only).
 * Returned as 422 {@code UNSUPPORTED_CURRENCY}: the request is valid, the business says no.
 */
public class UnsupportedCurrencyException extends ApiException {

    public UnsupportedCurrencyException(String currency) {
        super(ErrorCode.UNSUPPORTED_CURRENCY, "Currency " + currency + " is not supported; only INR is supported");
    }
}

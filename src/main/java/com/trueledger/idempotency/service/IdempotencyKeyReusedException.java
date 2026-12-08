package com.trueledger.idempotency.service;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/**
 * The key was already used for a DIFFERENT request (other body or endpoint). Almost always a
 * client bug (a reused key for a new operation). 422 IDEMPOTENCY_KEY_REUSED; nothing executed.
 */
public class IdempotencyKeyReusedException extends ApiException {

    public IdempotencyKeyReusedException() {
        super(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                "This Idempotency-Key was already used for a different request; use a new key for a new operation");
    }
}

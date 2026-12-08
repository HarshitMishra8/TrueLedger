package com.trueledger.common.error;

/** The caller's ROLE may not perform this operation at all. 403 {@code FORBIDDEN}. */
public class ForbiddenException extends ApiException {

    public ForbiddenException(String detail) {
        super(ErrorCode.FORBIDDEN, detail);
    }
}

package com.trueledger.common.error;

import java.util.Objects;

/**
 * Base class for expected, client-facing failures (not found, business rule violated, ...).
 *
 * <p>Its message is shown to the client as the ProblemDetail "detail", so it must never
 * contain SQL, stack traces or other internals. Unexpected failures should NOT extend this
 * class; they are logged and returned as a generic {@link ErrorCode#INTERNAL_ERROR}.
 *
 * <p>Pure Java (no Spring), so domain code can throw it.
 */
public abstract class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    protected ApiException(ErrorCode errorCode, String detail) {
        super(detail);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}

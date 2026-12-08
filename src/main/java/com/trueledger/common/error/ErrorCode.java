package com.trueledger.common.error;

/**
 * Stable, machine-readable error codes returned in every error response (the "code" field
 * of the RFC 9457 ProblemDetail).
 *
 * <p>The code and its meaning are part of the public API contract: clients branch on them,
 * so never rename or reuse one. The human-readable message may change freely.
 *
 * <p>The HTTP status is a plain int (not Spring's HttpStatus) so that domain classes can
 * throw {@link ApiException}s without depending on Spring.
 */
public enum ErrorCode {

    // 400: the request itself is wrong (shape, syntax, field rules).
    VALIDATION_FAILED(400, "Validation failed"),
    MALFORMED_REQUEST(400, "Malformed request"),
    INVALID_AMOUNT(400, "Invalid amount"),
    IDEMPOTENCY_KEY_INVALID(400, "Invalid idempotency key"),

    // 401: who are you? (no/invalid/expired token, or wrong email/password at login)
    UNAUTHORIZED(401, "Unauthorized"),
    INVALID_CREDENTIALS(401, "Invalid credentials"),

    // 403: we know who you are, and your ROLE may not call this endpoint at all.
    // (Someone else's account is a 404, not a 403: see AccountAccess.)
    FORBIDDEN(403, "Forbidden"),

    // 404: the thing does not exist (or, from M10, the caller may not see it).
    ACCOUNT_NOT_FOUND(404, "Account not found"),
    TRANSACTION_NOT_FOUND(404, "Transaction not found"),
    RECONCILIATION_REPORT_NOT_FOUND(404, "Reconciliation report not found"),
    RESOURCE_NOT_FOUND(404, "Resource not found"),

    // 409: the request collided with a concurrent one (lock wait timed out, deadlock victim).
    // Nothing was changed; the client may retry (with the same Idempotency-Key from M7).
    CONCURRENCY_CONFLICT(409, "Concurrency conflict"),
    // 409, NOT retryable: the transaction already has its (single) reversal.
    TRANSACTION_ALREADY_REVERSED(409, "Transaction already reversed"),
    EMAIL_ALREADY_REGISTERED(409, "Email already registered"),

    // 405 / 415: the right URL, but the wrong HTTP method or content type.
    METHOD_NOT_ALLOWED(405, "Method not allowed"),
    UNSUPPORTED_MEDIA_TYPE(415, "Unsupported media type"),

    // 422: the request is well-formed but breaks a business rule.
    UNSUPPORTED_CURRENCY(422, "Unsupported currency"),
    INSUFFICIENT_FUNDS(422, "Insufficient funds"),
    AMOUNT_LIMIT_EXCEEDED(422, "Amount limit exceeded"),
    ACCOUNT_NOT_ACTIVE(422, "Account not active"),
    ACCOUNT_NOT_ELIGIBLE(422, "Account not eligible"),
    SAME_ACCOUNT_TRANSFER(422, "Same account transfer"),
    IDEMPOTENCY_KEY_REUSED(422, "Idempotency key reused"),
    TRANSACTION_NOT_REVERSIBLE(422, "Transaction not reversible"),

    // 500: our fault. Details go to the logs, never to the client.
    INTERNAL_ERROR(500, "Internal server error");

    private final int httpStatus;
    private final String title;

    ErrorCode(int httpStatus, String title) {
        this.httpStatus = httpStatus;
        this.title = title;
    }

    public int httpStatus() {
        return httpStatus;
    }

    /** Short, fixed summary of the problem type (the ProblemDetail "title"). */
    public String title() {
        return title;
    }
}

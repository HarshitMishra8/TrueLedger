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

    // 404: the thing does not exist (or, from M10, the caller may not see it).
    ACCOUNT_NOT_FOUND(404, "Account not found"),
    RESOURCE_NOT_FOUND(404, "Resource not found"),

    // 405 / 415: the right URL, but the wrong HTTP method or content type.
    METHOD_NOT_ALLOWED(405, "Method not allowed"),
    UNSUPPORTED_MEDIA_TYPE(415, "Unsupported media type"),

    // 422: the request is well-formed but breaks a business rule.
    UNSUPPORTED_CURRENCY(422, "Unsupported currency"),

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

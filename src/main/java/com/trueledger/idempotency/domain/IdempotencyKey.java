package com.trueledger.idempotency.domain;

import java.util.regex.Pattern;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/**
 * The client-chosen {@code Idempotency-Key} header value. One key = one intended operation:
 * the client generates it once (a UUID is ideal) and sends the SAME key on every retry.
 *
 * <p>Rules: required, 1 to 255 characters (matches the VARCHAR(255) column), only
 * {@code A-Z a-z 0-9 . _ : -}. A strict charset keeps keys safe to log and compare.
 */
public record IdempotencyKey(String value) {

    public static final String HEADER = "Idempotency-Key";
    private static final int MAX_LENGTH = 255;
    private static final Pattern ALLOWED = Pattern.compile("^[A-Za-z0-9._:-]+$");

    public IdempotencyKey {
        if (value == null || value.isEmpty()) {
            throw new InvalidIdempotencyKeyException("The " + HEADER + " header is required for this request");
        }
        if (value.length() > MAX_LENGTH) {
            throw new InvalidIdempotencyKeyException(HEADER + " must be at most " + MAX_LENGTH + " characters");
        }
        if (!ALLOWED.matcher(value).matches()) {
            throw new InvalidIdempotencyKeyException(HEADER + " may only contain letters, digits and . _ : -");
        }
    }

    /** 400 IDEMPOTENCY_KEY_INVALID. The message never echoes the submitted value. */
    public static class InvalidIdempotencyKeyException extends ApiException {
        InvalidIdempotencyKeyException(String detail) {
            super(ErrorCode.IDEMPOTENCY_KEY_INVALID, detail);
        }
    }
}

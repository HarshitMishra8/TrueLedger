package com.trueledger.idempotency.service;

import java.util.Objects;
import java.util.UUID;

/**
 * An HTTP response that can be stored and replayed: status, the ledger transaction it
 * created (for the Location header) and the JSON body.
 *
 * @param replayed true when served from a stored record instead of doing the work again
 */
public record IdempotentResponse(int status, UUID transactionId, String jsonBody, boolean replayed) {

    public IdempotentResponse {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(jsonBody, "jsonBody");
    }

    /** The response of work just done (not a replay). */
    public static IdempotentResponse fresh(int status, UUID transactionId, String jsonBody) {
        return new IdempotentResponse(status, transactionId, jsonBody, false);
    }
}

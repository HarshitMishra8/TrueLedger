package com.trueledger.transfer.api;

import jakarta.validation.constraints.Size;

/**
 * Optional body of {@code POST /api/v1/transactions/{id}/reversals}, e.g.
 * {@code {"description":"Deposited to the wrong account"}}. The amount and accounts are NOT
 * client input: they are copied from the original transaction.
 */
public record ReversalRequest(
        @Size(max = 500, message = "must be at most 500 characters") String description) {
}

package com.trueledger.transfer.api;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/transfers}, e.g.
 * {@code {"fromAccountId":"...","toAccountId":"...","amount":"250.00","description":"Rent share"}}.
 */
public record TransferRequest(
        @NotNull(message = "is required") UUID fromAccountId,
        @NotNull(message = "is required") UUID toAccountId,
        @NotNull(message = "is required") String amount,
        @Size(max = 500, message = "must be at most 500 characters") String description) {
}

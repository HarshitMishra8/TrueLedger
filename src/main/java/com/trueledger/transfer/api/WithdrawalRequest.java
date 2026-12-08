package com.trueledger.transfer.api;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /api/v1/withdrawals}. Same shape and rules as {@link DepositRequest}. */
public record WithdrawalRequest(
        @NotNull(message = "is required") UUID accountId,
        @NotNull(message = "is required") String amount,
        @Size(max = 500, message = "must be at most 500 characters") String description) {
}

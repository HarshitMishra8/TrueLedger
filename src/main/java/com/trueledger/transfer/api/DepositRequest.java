package com.trueledger.transfer.api;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/deposits}, e.g.
 * {@code {"accountId":"0193...","amount":"500.00","description":"Salary"}}.
 *
 * <p>{@code amount} is a String on purpose (a JSON number is rejected, see JacksonConfig);
 * its format and limit are checked by MoneyMovementRules (400 INVALID_AMOUNT / 422).
 */
public record DepositRequest(
        @NotNull(message = "is required") UUID accountId,
        @NotNull(message = "is required") String amount,
        @Size(max = 500, message = "must be at most 500 characters") String description) {
}

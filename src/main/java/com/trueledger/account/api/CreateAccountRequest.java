package com.trueledger.account.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Body of {@code POST /api/v1/accounts}, e.g. {@code {"currency":"INR"}}.
 *
 * <p>Only the SHAPE is validated here (400 VALIDATION_FAILED). Whether the currency is
 * supported is a business rule checked in the domain (422 UNSUPPORTED_CURRENCY).
 * The type is not a request field: customers can only open LIABILITY accounts.
 */
public record CreateAccountRequest(
        @NotNull(message = "is required")
        @Pattern(regexp = "^[A-Z]{3}$", message = "must be a 3-letter uppercase ISO 4217 code")
        String currency) {
}

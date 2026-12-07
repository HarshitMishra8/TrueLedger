package com.trueledger.account.api;

import java.time.Instant;
import java.util.UUID;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountStatus;
import com.trueledger.account.domain.AccountType;

/**
 * Public view of an account. Deliberately a separate record, never the JPA entity, so the
 * API contract does not change when the table does. The balance has its own endpoint.
 */
public record AccountResponse(
        UUID id,
        String accountNumber,
        AccountType type,
        String currency,
        AccountStatus status,
        boolean overdraftAllowed,
        Instant createdAt) {

    static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getAccountNumber(),
                account.getType(),
                account.getCurrency(),
                account.getStatus(),
                account.isOverdraftAllowed(),
                account.getCreatedAt());
    }
}

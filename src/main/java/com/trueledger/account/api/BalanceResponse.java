package com.trueledger.account.api;

import java.util.UUID;

import com.trueledger.account.domain.Account;

/**
 * Balance of an account, e.g. {@code {"accountId":"...","currency":"INR","balance":"1250.50"}}.
 *
 * <p>The amount is a STRING with exactly two decimals, never a JSON number: many JSON
 * clients (JavaScript included) parse numbers as binary floating point, which cannot
 * represent most decimal amounts exactly.
 */
public record BalanceResponse(UUID accountId, String currency, String balance) {

    static BalanceResponse from(Account account) {
        return new BalanceResponse(account.getId(), account.getCurrency(), account.getBalance().toDecimalString());
    }
}

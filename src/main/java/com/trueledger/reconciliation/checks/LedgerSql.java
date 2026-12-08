package com.trueledger.reconciliation.checks;

import java.util.Arrays;
import java.util.stream.Collectors;

import com.trueledger.account.domain.AccountType;

/** SQL fragments shared by the checks. */
final class LedgerSql {

    private LedgerSql() {
    }

    /**
     * Account types where a DEBIT increases the balance, e.g. {@code 'ASSET','EXPENSE'}. Built
     * from {@link AccountType#isDebitNormal()} so the rule exists once (the same one the
     * LedgerEngine uses), not copied by hand into SQL.
     */
    static final String DEBIT_NORMAL_TYPES = Arrays.stream(AccountType.values())
            .filter(AccountType::isDebitNormal)
            .map(t -> "'" + t.name() + "'")
            .collect(Collectors.joining(","));

    /**
     * Effect of entry {@code e} on account {@code a}'s balance (normal-side terms): +amount if the
     * entry is on the account's normal side, -amount otherwise. Requires aliases {@code a}, {@code e}.
     */
    static final String SIGNED_AMOUNT =
            "CASE WHEN (a.type IN (" + DEBIT_NORMAL_TYPES + ")) = (e.direction = 'DEBIT') "
                    + "THEN e.amount ELSE -e.amount END";
}

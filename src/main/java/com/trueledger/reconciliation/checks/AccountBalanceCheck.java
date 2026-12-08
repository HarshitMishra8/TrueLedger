package com.trueledger.reconciliation.checks;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.trueledger.reconciliation.domain.Discrepancy;

/**
 * Every account: the cached {@code accounts.balance} equals the signed sum of its entries.
 * The entries are the source of truth; the cached balance is a copy kept for fast reads and
 * row locking. An account with no entries must have balance 0 (LEFT JOIN + coalesce).
 */
@Component
public class AccountBalanceCheck implements ReconciliationCheck {

    public static final String NAME = "ACCOUNT_BALANCE_MATCHES_ENTRIES";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
        return jdbc.query("""
                SELECT a.id, a.account_number, a.balance,
                       coalesce(sum(%s), 0) AS from_entries
                  FROM accounts a
                  LEFT JOIN ledger_entries e ON e.account_id = a.id
                 GROUP BY a.id
                HAVING a.balance <> coalesce(sum(%s), 0)
                 ORDER BY a.id
                 LIMIT ?""".formatted(LedgerSql.SIGNED_AMOUNT, LedgerSql.SIGNED_AMOUNT),
                (rs, i) -> new Discrepancy(NAME, "ACCOUNT", rs.getString("id"),
                        "Cached balance differs from the sum of entries",
                        Map.of("accountNumber", rs.getString("account_number"),
                                "cachedBalance", rs.getLong("balance"),
                                "sumOfEntries", rs.getBigDecimal("from_entries").toPlainString())),
                limit);
    }
}

package com.trueledger.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Asserts the ledger's core invariants straight from the database. Call it at the end of
 * every integration and concurrency test that moves money (M4 onwards).
 *
 * <p>Checks:
 * <ol>
 *   <li>Global: sum of all DEBIT amounts = sum of all CREDIT amounts.</li>
 *   <li>No non-overdraft account has a negative balance.</li>
 *   <li>Per given account: cached balance = sum of its entries (normal-side signed).</li>
 *   <li>Per given account: the latest entry's balance_after = cached balance, and every
 *       entry's balance_after = previous balance_after +/- its amount (the chain).</li>
 * </ol>
 * Checks 3 and 4 are scoped to the accounts a test names, because LedgerDbInvariantsIT
 * deliberately inserts raw entries without touching balances, to test the DB on its own.
 */
public final class LedgerInvariants {

    private LedgerInvariants() {
    }

    public static void assertHold(JdbcTemplate jdbc, Collection<UUID> accountIds) {
        // 1. Global double-entry. sum(bigint) is NUMERIC in PostgreSQL, so no overflow.
        Map<String, Object> totals = jdbc.queryForMap("""
                SELECT coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)  AS debits,
                       coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits
                  FROM ledger_entries""");
        assertThat(totals.get("debits")).as("global debits = credits").isEqualTo(totals.get("credits"));

        // 2. Overdraft. The DB CHECK should make this impossible; asserting it costs nothing.
        assertThat(jdbc.queryForList(
                "SELECT account_number FROM accounts WHERE NOT overdraft_allowed AND balance < 0", String.class))
                .as("non-overdraft accounts with a negative balance").isEmpty();

        for (UUID id : accountIds) {
            assertBalanceMatchesEntries(jdbc, id);
            assertBalanceAfterChain(jdbc, id);
        }
    }

    private static void assertBalanceMatchesEntries(JdbcTemplate jdbc, UUID accountId) {
        // An entry increases the balance when its direction is the account's normal side.
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT a.balance,
                       coalesce(sum(CASE WHEN (e.direction = 'DEBIT') = (a.type IN ('ASSET', 'EXPENSE'))
                                         THEN e.amount ELSE -e.amount END), 0)::bigint AS from_entries
                  FROM accounts a
                  LEFT JOIN ledger_entries e ON e.account_id = a.id
                 WHERE a.id = ?
                 GROUP BY a.id, a.balance""", accountId);
        assertThat(row.get("balance")).as("cached balance = sum of entries for %s", accountId)
                .isEqualTo(row.get("from_entries"));
    }

    private static void assertBalanceAfterChain(JdbcTemplate jdbc, UUID accountId) {
        List<Map<String, Object>> entries = jdbc.queryForList("""
                SELECT e.direction, e.amount, e.balance_after, a.type, a.balance
                  FROM ledger_entries e JOIN accounts a ON a.id = e.account_id
                 WHERE e.account_id = ?
                 ORDER BY e.id""", accountId);
        long running = 0;
        for (Map<String, Object> e : entries) {
            boolean debitNormal = List.of("ASSET", "EXPENSE").contains((String) e.get("type"));
            boolean increases = "DEBIT".equals(e.get("direction")) == debitNormal;
            long amount = (Long) e.get("amount");
            running = increases ? running + amount : running - amount;
            assertThat(e.get("balance_after")).as("balance_after chain for %s", accountId).isEqualTo(running);
        }
        if (!entries.isEmpty()) {
            assertThat(entries.getLast().get("balance")).as("latest balance_after = balance for %s", accountId)
                    .isEqualTo(running);
        }
    }
}

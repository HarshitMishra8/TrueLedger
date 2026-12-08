package com.trueledger.reconciliation.checks;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.trueledger.reconciliation.domain.Discrepancy;

/**
 * Every entry's {@code balance_after} equals the running sum of the account's entries up to and
 * including it (ordered by entry id).
 *
 * <p>Why id order is the posting order per account: entries are inserted while the account row
 * is locked, so a later transaction on the same account inserts later and gets a larger
 * identity value.
 *
 * <p>Reports only the FIRST broken entry per account (DISTINCT ON): if one historical amount is
 * wrong, every later entry also mismatches, and the first one is where to start investigating.
 */
@Component
public class BalanceAfterChainCheck implements ReconciliationCheck {

    public static final String NAME = "BALANCE_AFTER_CHAIN";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
        return jdbc.query("""
                SELECT * FROM (
                    SELECT DISTINCT ON (account_id) id, account_id, transaction_id, balance_after, running
                      FROM (SELECT e.id, e.account_id, e.transaction_id, e.balance_after,
                                   sum(%s) OVER (PARTITION BY e.account_id ORDER BY e.id) AS running
                              FROM ledger_entries e
                              JOIN accounts a ON a.id = e.account_id) chain
                     WHERE balance_after <> running
                     ORDER BY account_id, id) first_break
                 ORDER BY id
                 LIMIT ?""".formatted(LedgerSql.SIGNED_AMOUNT),
                (rs, i) -> new Discrepancy(NAME, "ENTRY", rs.getString("id"),
                        "balance_after differs from the running sum of entries",
                        Map.of("accountId", rs.getString("account_id"),
                                "transactionId", rs.getString("transaction_id"),
                                "balanceAfter", rs.getLong("balance_after"),
                                "runningSum", rs.getBigDecimal("running").toPlainString())),
                limit);
    }
}

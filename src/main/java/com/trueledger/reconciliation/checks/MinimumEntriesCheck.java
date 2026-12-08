package com.trueledger.reconciliation.checks;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.trueledger.reconciliation.domain.Discrepancy;

/**
 * Every transaction has at least 2 entries. LEFT JOIN so a header with ZERO entries is found
 * too (the balanced check cannot see it: it only looks at existing entries).
 */
@Component
public class MinimumEntriesCheck implements ReconciliationCheck {

    public static final String NAME = "TRANSACTION_MIN_ENTRIES";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
        return jdbc.query("""
                SELECT t.id, count(e.id) AS entries
                  FROM ledger_transactions t
                  LEFT JOIN ledger_entries e ON e.transaction_id = t.id
                 GROUP BY t.id
                HAVING count(e.id) < 2
                 ORDER BY t.id
                 LIMIT ?""",
                (rs, i) -> new Discrepancy(NAME, "TRANSACTION", rs.getString("id"),
                        "Transaction has fewer than 2 entries", Map.of("entries", rs.getLong("entries"))),
                limit);
    }
}

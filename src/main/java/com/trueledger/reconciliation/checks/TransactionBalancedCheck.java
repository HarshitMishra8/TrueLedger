package com.trueledger.reconciliation.checks;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.trueledger.reconciliation.domain.Discrepancy;

/** Every transaction: sum of DEBIT amounts = sum of CREDIT amounts. */
@Component
public class TransactionBalancedCheck implements ReconciliationCheck {

    public static final String NAME = "TRANSACTION_BALANCED";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
        return jdbc.query("""
                SELECT transaction_id,
                       coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)  AS debits,
                       coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits
                  FROM ledger_entries
                 GROUP BY transaction_id
                HAVING coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)
                    <> coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0)
                 ORDER BY transaction_id
                 LIMIT ?""",
                (rs, i) -> new Discrepancy(NAME, "TRANSACTION", rs.getString("transaction_id"),
                        "Debits do not equal credits",
                        Map.of("debits", rs.getBigDecimal("debits").toPlainString(),
                                "credits", rs.getBigDecimal("credits").toPlainString())),
                limit);
    }
}

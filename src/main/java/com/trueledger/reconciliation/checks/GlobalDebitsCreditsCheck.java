package com.trueledger.reconciliation.checks;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.trueledger.reconciliation.domain.Discrepancy;

/**
 * Whole ledger: total debits = total credits. Follows from per-transaction balance, but is
 * cheap, independent, and catches entries whose transaction is invisible to a join-based check.
 */
@Component
public class GlobalDebitsCreditsCheck implements ReconciliationCheck {

    public static final String NAME = "GLOBAL_DEBITS_EQUAL_CREDITS";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
        // sum(bigint) is NUMERIC in PostgreSQL: the total itself cannot overflow.
        Map<String, Object> totals = jdbc.queryForMap("""
                SELECT coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)  AS debits,
                       coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits
                  FROM ledger_entries""");
        BigDecimal debits = (BigDecimal) totals.get("debits");
        BigDecimal credits = (BigDecimal) totals.get("credits");
        if (debits.compareTo(credits) == 0 || limit < 1) {
            return List.of();
        }
        return List.of(new Discrepancy(NAME, "LEDGER", null, "Total debits do not equal total credits",
                Map.of("debits", debits.toPlainString(), "credits", credits.toPlainString())));
    }
}

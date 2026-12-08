package com.trueledger.reconciliation.checks;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

import com.trueledger.reconciliation.domain.Discrepancy;

/**
 * One independent invariant, verified from the raw ledger rows.
 *
 * <p>Checks use plain SQL (JdbcTemplate), not JPA: they are set-based questions over the whole
 * ledger ("which accounts' balance differs from the sum of their entries?"). PostgreSQL answers
 * them in one statement; loading entities would pull every row into memory.
 *
 * <p>Implementations are Spring beans; the service runs all of them in one read-only
 * REPEATABLE READ transaction, so they all see the same snapshot.
 */
public interface ReconciliationCheck {

    /** Stable name, used in reports and logs. Never rename (reports reference it). */
    String name();

    /**
     * @param limit return at most this many discrepancies (the service asks for one more than it
     *              stores, to detect truncation)
     * @return discrepancies in a deterministic order; empty if the invariant holds
     */
    List<Discrepancy> run(JdbcTemplate jdbc, int limit);
}

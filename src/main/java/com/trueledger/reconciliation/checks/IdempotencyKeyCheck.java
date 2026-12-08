package com.trueledger.reconciliation.checks;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.trueledger.idempotency.service.IdempotencyService;
import com.trueledger.reconciliation.domain.Discrepancy;

/**
 * No (user, Idempotency-Key) produced two transactions within the key's lifetime (24 h).
 *
 * <p>Why a time window: after a key expires and is cleaned up, reusing it is a NEW operation by
 * contract (tested in IdempotencyIT), so two transactions with the same key a day apart are
 * legal. Two within 24 h mean the idempotency guarantee was broken (a double charge).
 *
 * <p>There is deliberately no UNIQUE constraint on ledger_transactions(initiated_by, key), for
 * the same reason; this check is the after-the-fact verification instead. LAG() over a sorted
 * partition compares each transaction with the previous one for the same key: one sort, not
 * an N x N self-join.
 */
@Component
public class IdempotencyKeyCheck implements ReconciliationCheck {

    public static final String NAME = "IDEMPOTENCY_KEY_SINGLE_TRANSACTION";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
        return jdbc.query("""
                SELECT id, previous_id, initiated_by, idempotency_key
                  FROM (SELECT id, initiated_by, idempotency_key, created_at,
                               lag(id)         OVER w AS previous_id,
                               lag(created_at) OVER w AS previous_created_at
                          FROM ledger_transactions
                         WHERE idempotency_key IS NOT NULL
                        WINDOW w AS (PARTITION BY initiated_by, idempotency_key ORDER BY created_at, id)) t
                 WHERE previous_id IS NOT NULL
                   AND created_at - previous_created_at < make_interval(secs => ?)
                 ORDER BY id
                 LIMIT ?""",
                (rs, i) -> new Discrepancy(NAME, "TRANSACTION", rs.getString("id"),
                        "Idempotency key used by more than one transaction within its lifetime",
                        Map.of("previousTransactionId", rs.getString("previous_id"),
                                "userId", String.valueOf(rs.getString("initiated_by")),
                                "idempotencyKey", rs.getString("idempotency_key"))),
                IdempotencyService.TTL.toSeconds(), limit);
    }
}

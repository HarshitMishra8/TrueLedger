package com.trueledger.unit.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.trueledger.ledger.domain.LedgerInvariantViolationException;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.TransactionType;

/** Column limits are enforced before the INSERT, so they fail as clear invariant errors, not SQL errors. */
class LedgerTransactionTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    @Test
    void descriptionAndKeyLimitsMatchTheColumns() {
        assertThatThrownBy(() -> create("x".repeat(501), null)).isInstanceOf(LedgerInvariantViolationException.class);
        assertThatThrownBy(() -> create(null, "k".repeat(256))).isInstanceOf(LedgerInvariantViolationException.class);
    }

    @Test
    void valuesAtTheLimitsAreKept() {
        UUID user = UUID.randomUUID();
        LedgerTransaction t = LedgerTransaction.create(TransactionType.DEPOSIT, "INR", null, "k".repeat(255), user,
                "x".repeat(500), NOW);

        assertThat(t.getIdempotencyKey()).hasSize(255);
        assertThat(t.getInitiatedBy()).isEqualTo(user);
        assertThat(t.getDescription()).hasSize(500);
    }

    private static LedgerTransaction create(String description, String key) {
        return LedgerTransaction.create(TransactionType.DEPOSIT, "INR", null, key, null, description, NOW);
    }
}

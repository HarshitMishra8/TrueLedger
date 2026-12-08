package com.trueledger.unit.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.trueledger.idempotency.domain.IdempotencyKey;
import com.trueledger.idempotency.domain.IdempotencyRecord;
import com.trueledger.idempotency.service.IdempotencyCleanupJob;
import com.trueledger.idempotency.service.IdempotencyService;

class IdempotencyRecordTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00.123456789Z");
    private static final String HASH = "a".repeat(64);

    @Test
    void expiresExactlyOneTtlAfterCreationAtMicrosecondPrecision() {
        IdempotencyRecord r = start(Duration.ofHours(24));

        assertThat(r.getExpiresAt()).isEqualTo(Instant.parse("2026-12-09T10:00:00.123456Z"));
        assertThat(r.isCompleted()).isFalse();
    }

    @Test
    void ttlMustBePositive() { // matches ck_idempotency_expiry (expires_at > created_at)
        assertThatThrownBy(() -> start(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> start(Duration.ofSeconds(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void completesExactlyOnce() {
        IdempotencyRecord r = start(Duration.ofHours(24));
        r.complete(UUID.randomUUID(), 201, "{}");

        assertThat(r.isCompleted()).isTrue();
        assertThatThrownBy(() -> r.complete(UUID.randomUUID(), 201, "{}")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void matchesOnlyTheSameRequestHash() {
        IdempotencyRecord r = start(Duration.ofHours(24));

        assertThat(r.matches(HASH)).isTrue();
        assertThat(r.matches("b".repeat(64))).isFalse();
    }

    @Test
    void cleanupJobDeletesThroughTheService() {
        IdempotencyService service = mock(IdempotencyService.class);
        given(service.deleteExpired()).willReturn(3, 0);
        IdempotencyCleanupJob job = new IdempotencyCleanupJob(service);

        job.deleteExpiredRecords();
        job.deleteExpiredRecords(); // nothing to delete: still fine

        verify(service, org.mockito.Mockito.times(2)).deleteExpired();
    }

    private static IdempotencyRecord start(Duration ttl) {
        return IdempotencyRecord.start(UUID.randomUUID(), new IdempotencyKey("k-1"), HASH, "POST /api/v1/deposits", NOW, ttl);
    }
}

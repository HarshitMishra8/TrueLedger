package com.trueledger.idempotency.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes expired idempotency records every hour, so the table does not grow forever.
 *
 * <p>Safe with several app instances: the DELETE is idempotent (two instances deleting the
 * same expired rows is harmless), so no distributed lock (ShedLock) is needed here.
 */
@Component
public class IdempotencyCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanupJob.class);

    private final IdempotencyService idempotency;

    public IdempotencyCleanupJob(IdempotencyService idempotency) {
        this.idempotency = idempotency;
    }

    @Scheduled(fixedDelayString = "${trueledger.idempotency.cleanup-interval:PT1H}",
            initialDelayString = "${trueledger.idempotency.cleanup-interval:PT1H}")
    public void deleteExpiredRecords() {
        int deleted = idempotency.deleteExpired();
        if (deleted > 0) {
            log.info("Deleted {} expired idempotency records", deleted);
        }
    }
}

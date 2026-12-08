package com.trueledger.reconciliation.scheduler;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.trueledger.reconciliation.service.ReconciliationService;

/**
 * Nightly reconciliation (default 02:00 India time, when traffic is lowest).
 * {@code trueledger.reconciliation.cron=-} disables it.
 *
 * <p>Limitation: with several app instances, EACH instance runs it. That is harmless (the run is
 * read-only) but wasteful; a distributed lock (ShedLock) would fix it and is out of scope for v1.
 */
@Component
public class ReconciliationScheduler {

    private final ReconciliationService reconciliation;

    public ReconciliationScheduler(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(cron = "${trueledger.reconciliation.cron:0 0 2 * * *}",
            zone = "${trueledger.reconciliation.zone:Asia/Kolkata}")
    public void nightlyRun() {
        // The service logs and counts the outcome; an exception here would only reach the scheduler's log.
        reconciliation.run(ReconciliationService.SCHEDULER);
    }
}

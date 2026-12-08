package com.trueledger.reconciliation.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.trueledger.reconciliation.checks.ReconciliationCheck;
import com.trueledger.reconciliation.domain.Discrepancy;
import com.trueledger.reconciliation.domain.ReconciliationReport;
import com.trueledger.reconciliation.domain.ReportStatus;
import com.trueledger.reconciliation.repository.ReconciliationReportRepository;

import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs every {@link ReconciliationCheck} and records the outcome in reconciliation_reports.
 *
 * <p>Three short transactions per run, on purpose:
 * <ol>
 *   <li><b>start</b>: INSERT the report as RUNNING and commit, so a run in progress is visible;</li>
 *   <li><b>checks</b>: ONE read-only REPEATABLE READ transaction for all checks. In PostgreSQL that
 *       is a single snapshot: every check sees the ledger as of the same instant, even while
 *       deposits keep committing. (At READ COMMITTED each query would see a different moment,
 *       and two checks could disagree about a transaction that committed in between.)
 *       Readers never block writers (MVCC), so money keeps moving during a run;</li>
 *   <li><b>finish</b>: UPDATE the report with status, counts and discrepancies.</li>
 * </ol>
 * A check that throws marks the run ERROR (not verified). Because an SQL error aborts a
 * PostgreSQL transaction, the remaining checks are skipped and reported as not run.
 *
 * <p>The ledger is never "fixed" automatically: a discrepancy means a bug or tampering, and the
 * correction (a reversal/adjustment) needs a human who understands the cause.
 */
@Service
public class ReconciliationService {

    public static final String SCHEDULER = "SCHEDULER";
    static final String TRUNCATED = "TRUNCATED";

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final List<ReconciliationCheck> checks;
    private final ReconciliationReportRepository reports;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final MeterRegistry meters;
    private final Clock clock;
    private final int maxPerCheck;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate snapshotTx;

    public ReconciliationService(List<ReconciliationCheck> checks, ReconciliationReportRepository reports,
            JdbcTemplate jdbc, JsonMapper json, MeterRegistry meters, Clock clock,
            PlatformTransactionManager txManager,
            @Value("${trueledger.reconciliation.max-discrepancies-per-check:100}") int maxPerCheck) {
        // Deterministic order in every report.
        this.checks = checks.stream().sorted(Comparator.comparing(ReconciliationCheck::name)).toList();
        this.reports = reports;
        this.jdbc = jdbc;
        this.json = json;
        this.meters = meters;
        this.clock = clock;
        this.maxPerCheck = maxPerCheck;
        this.writeTx = new TransactionTemplate(txManager);
        this.snapshotTx = new TransactionTemplate(txManager);
        this.snapshotTx.setReadOnly(true);
        this.snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /**
     * Runs all checks now and returns the finished report.
     *
     * @param triggeredBy {@link #SCHEDULER} or the id of the user who asked
     */
    public ReconciliationReport run(String triggeredBy) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // Joining a caller's transaction would break the snapshot and the "RUNNING is visible" step.
            throw new IllegalStateException("ReconciliationService.run must not be called inside a transaction");
        }
        UUID reportId = writeTx.execute(s -> reports.save(ReconciliationReport.start(triggeredBy, clock.instant())).getId());

        List<Discrepancy> found = new ArrayList<>();
        int[] checksRun = {0};
        boolean errored = false;
        try {
            snapshotTx.executeWithoutResult(s -> {
                for (ReconciliationCheck check : checks) {
                    found.addAll(capped(check));
                    checksRun[0]++;
                }
            });
        } catch (RuntimeException e) {
            errored = true;
            // Index checksRun[0] is the check that threw; if all ran, the failure was at commit.
            String failedCheck = checksRun[0] < checks.size() ? checks.get(checksRun[0]).name() : "COMMIT";
            // Log the cause for operators; the report gets only the check name and exception type.
            log.error("Reconciliation {} could not run check {}", reportId, failedCheck, e);
            found.add(new Discrepancy(failedCheck, "CHECK", null,
                    "Check could not run; later checks were skipped",
                    Map.of("error", e.getClass().getSimpleName(), "checksSkipped", Math.max(0, checks.size() - checksRun[0] - 1))));
        }

        ReportStatus status = ReportStatus.finished(found.size(), errored);
        String body = json.writeValueAsString(found);
        ReconciliationReport report = writeTx.execute(s -> {
            ReconciliationReport r = reports.findById(reportId).orElseThrow();
            r.finish(status, checksRun[0], found.size(), body, clock.instant());
            return reports.save(r);
        });

        meters.counter("trueledger.reconciliation.runs", "status", status.name()).increment();
        if (status == ReportStatus.PASSED) {
            log.info("Reconciliation {} PASSED ({} checks)", reportId, checksRun[0]);
        } else {
            log.error("Reconciliation {} {}: {} discrepancies, {} of {} checks run",
                    reportId, status, found.size(), checksRun[0], checks.size());
        }
        return report;
    }

    @Transactional(readOnly = true)
    public ReconciliationReport get(UUID id) {
        return reports.findById(id).orElseThrow(() -> new ReconciliationReportNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public List<ReconciliationReport> latest(int limit) {
        return reports.findAllByOrderByStartedAtDesc(Limit.of(limit));
    }

    /** Asks for one more than it keeps: if that extra row exists, the list was cut off. */
    private List<Discrepancy> capped(ReconciliationCheck check) {
        List<Discrepancy> result = check.run(jdbc, maxPerCheck + 1);
        if (result.size() <= maxPerCheck) {
            return result;
        }
        List<Discrepancy> kept = new ArrayList<>(result.subList(0, maxPerCheck));
        kept.add(new Discrepancy(check.name(), TRUNCATED, null,
                "More than " + maxPerCheck + " discrepancies; only the first " + maxPerCheck + " are listed",
                Map.of("limit", maxPerCheck)));
        return kept;
    }
}

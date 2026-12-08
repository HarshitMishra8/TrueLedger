package com.trueledger.reconciliation.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Result of one reconciliation run. Created as RUNNING (committed at once, so an in-progress
 * run is visible), then finished exactly once with the outcome.
 */
@Entity
@Table(name = "reconciliation_reports")
public class ReconciliationReport {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private ReportStatus status;

    @Column(name = "checks_run", nullable = false)
    private int checksRun;

    @Column(name = "discrepancy_count", nullable = false)
    private int discrepancyCount;

    /** JSON array of {@link Discrepancy}, serialized by the service. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "discrepancies", nullable = false)
    private String discrepancies;

    @Column(name = "triggered_by", nullable = false, updatable = false, length = 64)
    private String triggeredBy;

    protected ReconciliationReport() {
    }

    public static ReconciliationReport start(String triggeredBy, Instant now) {
        Objects.requireNonNull(triggeredBy, "triggeredBy");
        ReconciliationReport report = new ReconciliationReport();
        report.triggeredBy = triggeredBy;
        report.startedAt = now.truncatedTo(ChronoUnit.MICROS); // PostgreSQL stores microseconds
        report.status = ReportStatus.RUNNING;
        report.discrepancies = "[]";
        return report;
    }

    public void finish(ReportStatus outcome, int checksRun, int discrepancyCount, String discrepanciesJson, Instant now) {
        if (status != ReportStatus.RUNNING) {
            throw new IllegalStateException("Report " + id + " is already finished (" + status + ")");
        }
        if (outcome == ReportStatus.RUNNING) {
            throw new IllegalArgumentException("A finished report cannot be RUNNING");
        }
        this.status = outcome;
        this.checksRun = checksRun;
        this.discrepancyCount = discrepancyCount;
        this.discrepancies = Objects.requireNonNull(discrepanciesJson, "discrepanciesJson");
        this.finishedAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getId() {
        return id;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public ReportStatus getStatus() {
        return status;
    }

    public int getChecksRun() {
        return checksRun;
    }

    public int getDiscrepancyCount() {
        return discrepancyCount;
    }

    public String getDiscrepancies() {
        return discrepancies;
    }

    public String getTriggeredBy() {
        return triggeredBy;
    }
}

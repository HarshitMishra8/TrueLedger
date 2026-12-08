package com.trueledger.unit.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.trueledger.reconciliation.domain.Discrepancy;
import com.trueledger.reconciliation.domain.ReconciliationReport;
import com.trueledger.reconciliation.domain.ReportStatus;

class ReconciliationReportTest {

    private static final Instant NOW = Instant.parse("2026-12-08T02:00:00.123456789Z");

    @ParameterizedTest
    @CsvSource({
            "0, false, PASSED",
            "3, false, FAILED",
            "0, true,  ERROR",   // could not verify: never a clean pass
            "3, true,  ERROR"})  // incomplete run with findings: still ERROR, findings kept in the report
    void statusFromOutcome(int discrepancies, boolean errored, ReportStatus expected) {
        assertThat(ReportStatus.finished(discrepancies, errored)).isEqualTo(expected);
    }

    @Test
    void startsRunningWithEmptyDiscrepanciesAndMicrosecondTime() {
        ReconciliationReport report = ReconciliationReport.start("SCHEDULER", NOW);

        assertThat(report.getStatus()).isEqualTo(ReportStatus.RUNNING);
        assertThat(report.getFinishedAt()).isNull(); // ck_recon_finished
        assertThat(report.getDiscrepancies()).isEqualTo("[]");
        assertThat(report.getStartedAt()).isEqualTo(Instant.parse("2026-12-08T02:00:00.123456Z"));
    }

    @Test
    void finishesExactlyOnce() {
        ReconciliationReport report = ReconciliationReport.start("SCHEDULER", NOW);
        report.finish(ReportStatus.PASSED, 6, 0, "[]", NOW.plusSeconds(1));

        assertThat(report.getFinishedAt()).isNotNull();
        assertThatThrownBy(() -> report.finish(ReportStatus.FAILED, 6, 1, "[]", NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cannotFinishAsRunning() {
        ReconciliationReport report = ReconciliationReport.start("SCHEDULER", NOW);

        assertThatThrownBy(() -> report.finish(ReportStatus.RUNNING, 0, 0, "[]", NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void discrepancyDetailsAreCopiedAndNeverNull() {
        java.util.HashMap<String, Object> details = new java.util.HashMap<>(Map.of("a", 1));
        Discrepancy d = new Discrepancy("CHECK", "ACCOUNT", "id", "msg", details);
        details.put("b", 2);

        assertThat(d.details()).containsOnlyKeys("a");
        assertThat(new Discrepancy("CHECK", "LEDGER", null, "msg", null).details()).isEmpty();
    }
}

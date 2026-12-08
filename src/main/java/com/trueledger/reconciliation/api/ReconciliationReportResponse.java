package com.trueledger.reconciliation.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.trueledger.reconciliation.domain.Discrepancy;
import com.trueledger.reconciliation.domain.ReconciliationReport;
import com.trueledger.reconciliation.domain.ReportStatus;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Public view of a reconciliation report. Amount details are in paise. */
public record ReconciliationReportResponse(
        UUID id,
        ReportStatus status,
        String triggeredBy,
        Instant startedAt,
        Instant finishedAt,
        int checksRun,
        int discrepancyCount,
        List<Discrepancy> discrepancies) {

    private static final TypeReference<List<Discrepancy>> LIST = new TypeReference<>() {
    };

    public static ReconciliationReportResponse from(ReconciliationReport r, JsonMapper json) {
        return new ReconciliationReportResponse(r.getId(), r.getStatus(), r.getTriggeredBy(), r.getStartedAt(),
                r.getFinishedAt(), r.getChecksRun(), r.getDiscrepancyCount(), json.readValue(r.getDiscrepancies(), LIST));
    }
}

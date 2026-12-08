package com.trueledger.reconciliation.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.repository.Repository;

import com.trueledger.reconciliation.domain.ReconciliationReport;

/** No delete: reports are part of the audit trail (and the app role has no DELETE grant). */
public interface ReconciliationReportRepository extends Repository<ReconciliationReport, UUID> {

    ReconciliationReport save(ReconciliationReport report);

    Optional<ReconciliationReport> findById(UUID id);

    /** Newest first; uses ix_recon_started_at. */
    List<ReconciliationReport> findAllByOrderByStartedAtDesc(Limit limit);
}

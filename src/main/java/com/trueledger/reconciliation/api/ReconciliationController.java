package com.trueledger.reconciliation.api;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import com.trueledger.common.user.CurrentUser;
import com.trueledger.reconciliation.domain.ReconciliationReport;
import com.trueledger.reconciliation.service.ReconciliationService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import tools.jackson.databind.json.JsonMapper;

/**
 * Admin endpoints for reconciliation. ADMIN-only (enforced in SecurityConfig: 403 otherwise).
 *
 * <p>{@code POST /runs} runs synchronously and returns 201 with the finished report, also when
 * the report says FAILED: the run itself was created successfully; the ledger's state is in
 * the body. No Idempotency-Key: a run is read-only, so repeating it moves no money.
 */
@RestController
public class ReconciliationController {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;

    private final ReconciliationService reconciliation;
    private final CurrentUser currentUser;
    private final JsonMapper json;

    public ReconciliationController(ReconciliationService reconciliation, CurrentUser currentUser, JsonMapper json) {
        this.reconciliation = reconciliation;
        this.currentUser = currentUser;
        this.json = json;
    }

    @PostMapping("/api/v1/reconciliation/runs")
    public ResponseEntity<ReconciliationReportResponse> run(UriComponentsBuilder uri) {
        ReconciliationReport report = reconciliation.run(currentUser.get().userId().toString());
        URI location = uri.path("/api/v1/reconciliation/reports/{id}").buildAndExpand(report.getId()).toUri();
        return ResponseEntity.created(location).body(ReconciliationReportResponse.from(report, json));
    }

    @GetMapping("/api/v1/reconciliation/reports")
    public List<ReconciliationReportResponse> latest(
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) @Min(1) @Max(MAX_PAGE_SIZE) int limit) {
        return reconciliation.latest(limit).stream().map(r -> ReconciliationReportResponse.from(r, json)).toList();
    }

    @GetMapping("/api/v1/reconciliation/reports/{id}")
    public ReconciliationReportResponse get(@PathVariable UUID id) {
        return ReconciliationReportResponse.from(reconciliation.get(id), json);
    }
}

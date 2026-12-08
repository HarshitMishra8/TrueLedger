package com.trueledger.unit.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import com.trueledger.common.user.Actor;
import com.trueledger.security.config.ProblemAuthHandlers;
import com.trueledger.security.config.SecurityConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.trueledger.common.config.JacksonConfig;
import com.trueledger.common.user.CurrentUser;
import com.trueledger.reconciliation.api.ReconciliationController;
import com.trueledger.reconciliation.domain.ReconciliationReport;
import com.trueledger.reconciliation.domain.ReportStatus;
import com.trueledger.reconciliation.service.ReconciliationReportNotFoundException;
import com.trueledger.reconciliation.service.ReconciliationService;

@WebMvcTest(ReconciliationController.class)
@Import({JacksonConfig.class, SecurityConfig.class, ProblemAuthHandlers.class})
@WithMockUser(roles = "ADMIN")
class ReconciliationControllerTest {

    private static final UUID REPORT = UUID.fromString("0193a5b2-7c00-7000-8000-0000000000bb");
    private static final UUID USER = UUID.fromString("0193a5b2-7c00-7000-8000-0000000000ff");
    private static final Instant NOW = Instant.parse("2026-12-08T02:00:00Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean ReconciliationService service;
    @MockitoBean CurrentUser currentUser;

    @BeforeEach
    void user() {
        given(currentUser.get()).willReturn(Actor.admin(USER));
    }

    @Test
    void runReturns201WithLocationAndTheReport() {
        String discrepancies = "[{\"check\":\"ACCOUNT_BALANCE_MATCHES_ENTRIES\",\"resourceType\":\"ACCOUNT\","
                + "\"resourceId\":\"x\",\"message\":\"m\",\"details\":{\"cachedBalance\":101}}]";
        given(service.run(USER.toString())).willReturn(report(ReportStatus.FAILED, 1, discrepancies));

        MvcTestResult result = mvc.post().uri("/api/v1/reconciliation/runs").exchange();

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).headers().hasValue("Location", "http://localhost/api/v1/reconciliation/reports/" + REPORT);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(result).bodyJson().extractingPath("$.triggeredBy").isEqualTo(USER.toString());
        assertThat(result).bodyJson().extractingPath("$.discrepancies[0].details.cachedBalance").isEqualTo(101);
    }

    @Test
    void reportsListDefaultsTo20AndValidatesLimit() {
        given(service.latest(anyInt())).willReturn(List.of(report(ReportStatus.PASSED, 0, "[]")));

        assertThat(mvc.get().uri("/api/v1/reconciliation/reports")).hasStatusOk()
                .bodyJson().extractingPath("$[0].status").isEqualTo("PASSED");
        verify(service).latest(20);

        for (String bad : new String[] {"0", "101", "abc"}) {
            assertThat(mvc.get().uri("/api/v1/reconciliation/reports?limit=" + bad))
                    .hasStatus(HttpStatus.BAD_REQUEST)
                    .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
        }
    }

    @Test
    void unknownReportIs404() {
        given(service.get(REPORT)).willThrow(new ReconciliationReportNotFoundException(REPORT));

        assertThat(mvc.get().uri("/api/v1/reconciliation/reports/{id}", REPORT))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.code").isEqualTo("RECONCILIATION_REPORT_NOT_FOUND");
    }

    @Test
    void getIsNotAllowedOnRuns() {
        assertThat(mvc.get().uri("/api/v1/reconciliation/runs")).hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
        verifyNoInteractions(service);
    }

    private static ReconciliationReport report(ReportStatus status, int count, String json) {
        ReconciliationReport r = ReconciliationReport.start(USER.toString(), NOW);
        ReflectionTestUtils.setField(r, "id", REPORT);
        r.finish(status, 6, count, json, NOW.plusSeconds(1));
        return r;
    }
}

package com.trueledger.concurrency;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.jayway.jsonpath.JsonPath;
import com.trueledger.account.service.AccountService;
import com.trueledger.integration.AbstractIntegrationTest;
import com.trueledger.support.ConcurrentRunner;
import com.trueledger.support.ConcurrentRunner.Outcome;
import com.trueledger.support.LedgerInvariants;

/**
 * CLAUDE.md requirement: 20 concurrent requests with the same Idempotency-Key produce exactly
 * one posting. One wins the INSERT into idempotency_records; the other 19 block on the unique
 * index until it commits, get a unique violation, and replay the stored response.
 */
@AutoConfigureMockMvc
class ConcurrentIdempotencyIT extends AbstractIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    MockMvcTester mvc;
    @Autowired AccountService accounts;
    @Autowired JdbcTemplate jdbc;

    private UUID cash;
    private UUID riya;

    @BeforeEach
    void setUp() {
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
        Actor customer = TestUsers.customer(jdbc);
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, customer));
        riya = accounts.openCustomerAccount(customer.userId(), "INR").getId();
    }

    @RepeatedTest(5)
    void twentyConcurrentRequestsWithTheSameKeyPostExactlyOnce() throws Exception {
        String key = "same-" + UUID.randomUUID();
        String body = "{\"accountId\":\"" + riya + "\",\"amount\":\"100.00\"}";

        List<Callable<MvcTestResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> mvc.post().uri("/api/v1/deposits").header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(body).exchange());
        }
        List<Outcome<MvcTestResult>> outcomes = ConcurrentRunner.runAtOnce(tasks);

        assertThat(outcomes).allMatch(Outcome::succeeded);
        List<MvcTestResult> results = outcomes.stream().map(Outcome::value).toList();
        assertThat(results).as("statuses").allMatch(r -> r.getResponse().getStatus() == 201);
        assertThat(results).filteredOn(r -> "false".equals(r.getResponse().getHeader("Idempotent-Replayed"))).hasSize(1);
        assertThat(results).filteredOn(r -> "true".equals(r.getResponse().getHeader("Idempotent-Replayed"))).hasSize(19);
        assertThat(results.stream().map(ConcurrentIdempotencyIT::transactionId).distinct()).hasSize(1);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_transactions WHERE idempotency_key = ?",
                Long.class, key)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, riya))
                .isEqualTo(10_000L);
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    /** Same key, two different bodies at the same time: one posts, the other gets 422. */
    @RepeatedTest(5)
    void concurrentSameKeyDifferentBodiesPostOnceAndRejectTheOther() throws Exception {
        String key = "clash-" + UUID.randomUUID();

        List<Outcome<MvcTestResult>> outcomes = ConcurrentRunner.runAtOnce(List.of(
                () -> deposit(key, "100.00"),
                () -> deposit(key, "999.00")));

        List<Integer> statuses = outcomes.stream().map(o -> o.value().getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(201, 422);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_transactions WHERE idempotency_key = ?",
                Long.class, key)).isEqualTo(1);
        long balance = jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, riya);
        assertThat(balance).isIn(10_000L, 99_900L);
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    private MvcTestResult deposit(String key, String amount) {
        return mvc.post().uri("/api/v1/deposits").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"accountId\":\"" + riya + "\",\"amount\":\"" + amount + "\"}").exchange();
    }

    private static String transactionId(MvcTestResult r) {
        try {
            return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

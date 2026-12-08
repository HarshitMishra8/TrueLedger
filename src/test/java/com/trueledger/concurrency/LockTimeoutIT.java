package com.trueledger.concurrency;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.trueledger.account.service.AccountService;
import com.trueledger.integration.AbstractIntegrationTest;
import com.trueledger.support.LedgerInvariants;
import com.trueledger.transfer.service.MoneyMovementService;
import com.trueledger.transfer.service.RequestMeta;

/**
 * A row lock held "forever" (e.g. a stuck transaction or an open psql session) must not
 * hang requests: after lock_timeout (5 s) the request fails with 409 CONCURRENCY_CONFLICT,
 * nothing is changed, and a retry after the lock is released succeeds.
 */
@AutoConfigureMockMvc
class LockTimeoutIT extends AbstractIntegrationTest {

    /** Direct service calls in these tests are not HTTP requests: no user, no key. */
    private static final RequestMeta NO_META = RequestMeta.system();

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired MoneyMovementService money;
    @Autowired JdbcTemplate jdbc;

    @Test
    void requestBlockedByAStuckLockGets409AfterTheTimeoutAndChangesNothing() throws Exception {
        Actor customer = TestUsers.customer(jdbc);
        MockMvcTester mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, customer));
        UUID riya = accounts.openCustomerAccount(customer.userId(), "INR").getId();
        money.deposit(riya, "100.00", null, NO_META);
        long transactionsBefore = count();
        String key = "lock-timeout-" + UUID.randomUUID();
        String withdrawal = "{\"accountId\":\"" + riya + "\",\"amount\":\"10.00\"}";

        try (Connection stuck = appConnection()) {
            stuck.setAutoCommit(false);
            try (PreparedStatement ps = stuck.prepareStatement("SELECT id FROM accounts WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, riya);
                ps.executeQuery(); // holds Riya's row lock until rollback below
            }

            long start = System.nanoTime();
            MvcTestResult blocked = mvc.post().uri("/api/v1/withdrawals").header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(withdrawal).exchange();
            Duration waited = Duration.ofNanos(System.nanoTime() - start);

            assertThat(blocked).hasStatus(HttpStatus.CONFLICT);
            assertThat(blocked).bodyJson().extractingPath("$.code").isEqualTo("CONCURRENCY_CONFLICT");
            assertThat(blocked).bodyText().doesNotContain("55P03", "lock timeout", "SQL");
            assertThat(waited).as("waited for lock_timeout, then gave up")
                    .isBetween(Duration.ofSeconds(4), Duration.ofSeconds(15));

            stuck.rollback(); // release the lock
        }

        assertThat(count()).isEqualTo(transactionsBefore);
        assertThat(balance(riya)).isEqualTo(10_000L);

        // Same request, SAME Idempotency-Key, lock gone: the failed attempt stored no record
        // (v1 semantics), so this is a fresh attempt and succeeds.
        assertThat(mvc.post().uri("/api/v1/withdrawals").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(withdrawal))
                .hasStatus(HttpStatus.CREATED)
                .headers().hasValue("Idempotent-Replayed", "false");
        assertThat(balance(riya)).isEqualTo(9_000L);
        LedgerInvariants.assertHold(jdbc, List.of(riya));
    }

    private long count() {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_transactions", Long.class);
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, id);
    }
}

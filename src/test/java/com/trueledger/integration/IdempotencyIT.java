package com.trueledger.integration;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.jayway.jsonpath.JsonPath;
import com.trueledger.idempotency.RequestHasher;
import com.trueledger.idempotency.domain.IdempotencyKey;
import com.trueledger.idempotency.service.IdempotencyService;
import com.trueledger.idempotency.service.IdempotentResponse;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.support.LedgerInvariants;
import com.trueledger.transfer.service.MoneyMovementService;
import com.trueledger.transfer.service.RequestMeta;

/** Idempotency-Key behaviour end to end against PostgreSQL (sequential cases). */
@AutoConfigureMockMvc
class IdempotencyIT extends AbstractIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    MockMvcTester mvc;
    Actor customer;
    @Autowired JdbcTemplate jdbc;
    @Autowired IdempotencyService idempotency;
    @Autowired MoneyMovementService money;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    private UUID cash;
    private UUID riya;
    private String key;

    @BeforeEach
    void setUp() throws Exception {
        customer = TestUsers.customer(jdbc);
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, customer));
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
        MvcTestResult created = mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"INR\"}").exchange();
        riya = UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
        key = "idem-" + UUID.randomUUID();
    }

    @Test
    void retryWithTheSameKeyReplaysTheResponseAndMovesMoneyOnce() throws Exception {
        MvcTestResult first = post("/api/v1/deposits", key, deposit("500.00", "Salary"));
        MvcTestResult retry = post("/api/v1/deposits", key, deposit("500.00", "Salary"));

        assertThat(first).hasStatus(HttpStatus.CREATED).headers().hasValue("Idempotent-Replayed", "false");
        assertThat(retry).hasStatus(HttpStatus.CREATED).headers().hasValue("Idempotent-Replayed", "true");
        assertThat(retry.getResponse().getHeader("Location")).isEqualTo(first.getResponse().getHeader("Location"));
        // Same JSON (JSONB storage normalizes spacing/key order, so compare as JSON, not bytes).
        assertThat(retry).bodyJson().isStrictlyEqualTo(first.getResponse().getContentAsString());

        assertThat(balance(riya)).isEqualTo(50_000L);
        assertThat(postingsWithKey(key)).isEqualTo(1);
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    @Test
    void recordAndLedgerTransactionStoreTheKeyAndTheUser() throws Exception {
        MvcTestResult first = post("/api/v1/deposits", key, deposit("1.00", null));
        String txnId = JsonPath.read(first.getResponse().getContentAsString(), "$.id");

        Map<String, Object> record = jdbc.queryForMap(
                "SELECT user_id, endpoint, transaction_id, response_status, "
                        + "(expires_at - created_at) = interval '24 hours' AS ttl_is_24h "
                        + "FROM idempotency_records WHERE idempotency_key = ?", key);
        assertThat(record).containsEntry("user_id", customer.userId())
                .containsEntry("endpoint", "POST /api/v1/deposits")
                .containsEntry("transaction_id", UUID.fromString(txnId))
                .containsEntry("response_status", 201)
                .containsEntry("ttl_is_24h", true);

        assertThat(jdbc.queryForMap("SELECT idempotency_key, initiated_by FROM ledger_transactions WHERE id = ?::uuid", txnId))
                .containsEntry("idempotency_key", key)
                .containsEntry("initiated_by", customer.userId());
    }

    @Test
    void sameKeyWithADifferentAmountIs422AndNothingMoves() {
        post("/api/v1/deposits", key, deposit("500.00", null));

        MvcTestResult reused = post("/api/v1/deposits", key, deposit("900.00", null));

        assertThat(reused).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(balance(riya)).isEqualTo(50_000L);
        assertThat(postingsWithKey(key)).isEqualTo(1);
    }

    @Test
    void sameKeyOnADifferentEndpointIs422() {
        post("/api/v1/deposits", key, deposit("500.00", null));

        assertThat(post("/api/v1/withdrawals", key, deposit("500.00", null)))
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(balance(riya)).isEqualTo(50_000L);
    }

    @Test
    void failedRequestStoresNothingSoARetryWithTheSameKeyIsAFreshAttempt() {
        // Withdraw ₹100 from ₹0: fails, and (v1 semantics) leaves no idempotency record.
        assertThat(post("/api/v1/withdrawals", key, deposit("100.00", null)))
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE idempotency_key = ?",
                Long.class, key)).isZero();

        post("/api/v1/deposits", "other-" + key, deposit("100.00", null));

        assertThat(post("/api/v1/withdrawals", key, deposit("100.00", null)))
                .hasStatus(HttpStatus.CREATED)
                .headers().hasValue("Idempotent-Replayed", "false");
        assertThat(balance(riya)).isZero();
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    @Test
    void keysAreScopedPerUser() {
        // An admin, so that it may deposit into the customer's account: only the KEY scoping is tested here.
        Actor otherUser = TestUsers.admin(jdbc);
        AtomicInteger executions = new AtomicInteger();
        String endpoint = "POST /api/v1/deposits";
        String hash = RequestHasher.hash(endpoint, Map.of("amount", "1.00"));

        for (Actor user : List.of(customer, otherUser)) {
            IdempotentResponse r = idempotency.execute(
                    new IdempotencyService.Request(user.userId(), new IdempotencyKey(key), endpoint, hash),
                    () -> {
                        executions.incrementAndGet();
                        PostedTransaction p = money.deposit(riya, "1.00", null, new RequestMeta(user, key));
                        return IdempotentResponse.fresh(201, p.transaction().getId(), "{}");
                    });
            assertThat(r.replayed()).isFalse();
        }
        assertThat(executions).hasValue(2); // same key, different users: two independent operations
        assertThat(balance(riya)).isEqualTo(200L);
    }

    @Test
    void afterExpiryAndCleanupTheKeyStartsANewOperation() {
        post("/api/v1/deposits", key, deposit("1.00", null));
        // Simulate 2 days passing (both columns move: CHECK expires_at > created_at).
        jdbc.update("UPDATE idempotency_records SET created_at = now() - interval '2 days', "
                + "expires_at = now() - interval '1 day' WHERE idempotency_key = ?", key);

        assertThat(idempotency.deleteExpired()).isGreaterThanOrEqualTo(1);

        assertThat(post("/api/v1/deposits", key, deposit("1.00", null)))
                .hasStatus(HttpStatus.CREATED)
                .headers().hasValue("Idempotent-Replayed", "false");
        assertThat(postingsWithKey(key)).isEqualTo(2); // documented contract: keys are remembered 24 h
    }

    @Test
    void replayKeepsNonAsciiTextIntact() {
        post("/api/v1/deposits", key, deposit("1.00", "किराया ₹"));

        assertThat(post("/api/v1/deposits", key, deposit("1.00", "किराया ₹")))
                .hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.description").isEqualTo("किराया ₹");
    }

    @Test
    void refusesToRunInsideACallersTransaction() {
        // Joining an outer transaction would make the replay-after-unique-violation impossible
        // (PostgreSQL aborts the whole transaction on the first error).
        org.springframework.transaction.support.TransactionTemplate outer =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> outer.executeWithoutResult(s -> idempotency.execute(
                new IdempotencyService.Request(customer.userId(), new IdempotencyKey(key), "POST /x", "a".repeat(64)),
                () -> IdempotentResponse.fresh(201, UUID.randomUUID(), "{}"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aDifferentConstraintViolationInTheWorkIsRethrownNotReplayedAndStoresNothing() {
        // e.g. a foreign-key error inside the posting: a real failure, not "someone used this key".
        var foreign = new org.springframework.dao.DataIntegrityViolationException("fk",
                new org.hibernate.exception.ConstraintViolationException("fk", new java.sql.SQLException("fk", "23503"),
                        "ledger_entries_account_id_fkey"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> idempotency.execute(
                new IdempotencyService.Request(customer.userId(), new IdempotencyKey(key), "POST /x", "a".repeat(64)),
                () -> { throw foreign; }))
                .isSameAs(foreign);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE idempotency_key = ?",
                Long.class, key)).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private MvcTestResult post(String uri, String idempotencyKey, String json) {
        return mvc.post().uri(uri).header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private String deposit(String amount, String description) {
        return "{\"accountId\":\"" + riya + "\",\"amount\":\"" + amount + "\""
                + (description == null ? "" : ",\"description\":\"" + description + "\"") + "}";
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, id);
    }

    private long postingsWithKey(String k) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_transactions WHERE idempotency_key = ?", Long.class, k);
    }
}

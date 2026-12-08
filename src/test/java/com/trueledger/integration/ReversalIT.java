package com.trueledger.integration;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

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
import com.trueledger.support.LedgerInvariants;

/** Reversals end to end over HTTP against PostgreSQL. */
@AutoConfigureMockMvc
class ReversalIT extends AbstractIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired JdbcTemplate jdbc;
    MockMvcTester mvc;

    private UUID cash;
    private UUID riya;
    private UUID arjun;

    @BeforeEach
    void setUp() throws Exception {
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, TestUsers.admin(jdbc))); // reversals are ADMIN-only
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
        riya = openAccount();
        arjun = openAccount();
    }

    @Test
    void reversingADepositTakesTheMoneyBackAndKeepsBothTransactions() throws Exception {
        long cashBefore = balance(cash);
        String deposit = txnId(post("/api/v1/deposits", body(riya, "500.00")));

        MvcTestResult reversal = reverse(deposit, "{\"description\":\"Wrong account\"}");

        assertThat(reversal).hasStatus(HttpStatus.CREATED);
        assertThat(reversal).bodyJson().extractingPath("$.type").isEqualTo("REVERSAL");
        assertThat(reversal).bodyJson().extractingPath("$.reversesTransactionId").isEqualTo(deposit);
        assertThat(reversal).bodyJson().extractingPath("$.amount").isEqualTo("500.00");
        assertThat(reversal).bodyJson().extractingPath("$.description").isEqualTo("Wrong account");
        // Mirror: original was DEBIT cash / CREDIT riya.
        assertThat(reversal).bodyJson().extractingPath("$.entries[?(@.accountId=='" + cash + "')].direction")
                .asArray().containsExactly("CREDIT");
        assertThat(reversal).bodyJson().extractingPath("$.entries[?(@.accountId=='" + riya + "')].direction")
                .asArray().containsExactly("DEBIT");

        assertThat(balance(riya)).isZero();
        assertThat(balance(cash)).isEqualTo(cashBefore);
        // History kept: Riya's statement shows the deposit AND its reversal.
        assertThat(mvc.get().uri("/api/v1/accounts/{id}/transactions", riya))
                .bodyJson().extractingPath("$.items[*].type").asArray().containsExactly("REVERSAL", "DEPOSIT");
        // The original is unchanged and still readable.
        assertThat(mvc.get().uri("/api/v1/transactions/{id}", deposit))
                .hasStatusOk().bodyJson().extractingPath("$.type").isEqualTo("DEPOSIT");
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    @Test
    void reversingATransferAndAWithdrawalRestoresBothSides() throws Exception {
        post("/api/v1/deposits", body(riya, "1000.00"));
        String transfer = txnId(post("/api/v1/transfers",
                "{\"fromAccountId\":\"" + riya + "\",\"toAccountId\":\"" + arjun + "\",\"amount\":\"300.00\"}"));
        String withdrawal = txnId(post("/api/v1/withdrawals", body(riya, "200.00")));

        assertThat(reverse(transfer, null)).hasStatus(HttpStatus.CREATED);
        assertThat(reverse(withdrawal, null)).hasStatus(HttpStatus.CREATED)
                .bodyJson().extractingPath("$.description").isEqualTo("Reversal of " + withdrawal);

        assertThat(balance(riya)).isEqualTo(100_000L);
        assertThat(balance(arjun)).isZero();
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya, arjun));
    }

    @Test
    void secondReversalIs409AndMovesNothing() throws Exception {
        String deposit = txnId(post("/api/v1/deposits", body(riya, "500.00")));
        reverse(deposit, null);
        post("/api/v1/deposits", body(riya, "500.00")); // so a second reversal WOULD have the funds

        MvcTestResult again = reverse(deposit, null); // new key: a genuinely new request, not a retry

        assertProblem(again, HttpStatus.CONFLICT, "TRANSACTION_ALREADY_REVERSED");
        assertThat(balance(riya)).isEqualTo(50_000L);
        assertThat(reversalsOf(deposit)).isEqualTo(1);
    }

    @Test
    void retryOfTheSameReversalRequestReplaysInsteadOf409() throws Exception {
        String deposit = txnId(post("/api/v1/deposits", body(riya, "500.00")));
        String key = "rev-" + UUID.randomUUID();

        MvcTestResult first = reverse(deposit, key, null);
        MvcTestResult retry = reverse(deposit, key, null);

        assertThat(retry).hasStatus(HttpStatus.CREATED).headers().hasValue("Idempotent-Replayed", "true");
        assertThat(txnId(retry)).isEqualTo(txnId(first));
        // Same key for a DIFFERENT transaction is a client bug: 422.
        String other = txnId(post("/api/v1/deposits", body(riya, "1.00")));
        assertProblem(reverse(other, key, null), HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED");
        assertThat(reversalsOf(deposit)).isEqualTo(1);
    }

    @Test
    void aReversalCannotItselfBeReversed() throws Exception {
        String deposit = txnId(post("/api/v1/deposits", body(riya, "500.00")));
        String reversal = txnId(reverse(deposit, null));

        assertProblem(reverse(reversal, null), HttpStatus.UNPROCESSABLE_CONTENT, "TRANSACTION_NOT_REVERSIBLE");
        assertThat(balance(riya)).isZero();
    }

    @Test
    void reversingADepositWhoseMoneyWasSpentIs422AndChangesNothing() throws Exception {
        String deposit = txnId(post("/api/v1/deposits", body(riya, "500.00")));
        post("/api/v1/transfers", "{\"fromAccountId\":\"" + riya + "\",\"toAccountId\":\"" + arjun + "\",\"amount\":\"400.00\"}");
        long transactionsBefore = count("ledger_transactions");

        assertProblem(reverse(deposit, null), HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS");

        assertThat(balance(riya)).isEqualTo(10_000L);
        assertThat(count("ledger_transactions")).isEqualTo(transactionsBefore);
        assertThat(reversalsOf(deposit)).isZero(); // still reversible later, once funds return
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya, arjun));
    }

    @Test
    void closedAccountBlocksTheReversalButFrozenDoesNot() throws Exception {
        String toRiya = txnId(post("/api/v1/deposits", body(riya, "5.00")));
        String toArjun = txnId(post("/api/v1/deposits", body(arjun, "5.00")));
        jdbc.update("UPDATE accounts SET status = 'CLOSED' WHERE id = ?", riya);
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", arjun);

        assertProblem(reverse(toRiya, null), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ACTIVE");
        assertThat(reverse(toArjun, null)).hasStatus(HttpStatus.CREATED);
        assertThat(balance(arjun)).isZero();
    }

    @Test
    void unknownTransactionIs404() {
        assertProblem(reverse(UUID.randomUUID().toString(), null), HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND");
    }

    @Test
    void reversalRowRecordsTheLinkKeyAndUser() throws Exception {
        String deposit = txnId(post("/api/v1/deposits", body(riya, "1.00")));
        String key = "rev-" + UUID.randomUUID();
        String reversal = txnId(reverse(deposit, key, null));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT type, reverses_transaction_id, idempotency_key, initiated_by IS NOT NULL AS has_user "
                        + "FROM ledger_transactions WHERE id = ?::uuid", reversal);
        assertThat(row).containsEntry("type", "REVERSAL")
                .containsEntry("reverses_transaction_id", UUID.fromString(deposit))
                .containsEntry("idempotency_key", key)
                .containsEntry("has_user", true);
    }

    // ------------------------------------------------------------------ helpers

    private UUID openAccount() throws Exception {
        MvcTestResult created = mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"INR\"}").exchange();
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult reverse(String transactionId, String json) {
        return reverse(transactionId, UUID.randomUUID().toString(), json);
    }

    private MvcTestResult reverse(String transactionId, String key, String json) {
        var request = mvc.post().uri("/api/v1/transactions/{id}/reversals", transactionId).header("Idempotency-Key", key);
        if (json != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return request.exchange();
    }

    private static String body(UUID account, String amount) {
        return "{\"accountId\":\"" + account + "\",\"amount\":\"" + amount + "\"}";
    }

    private static String txnId(MvcTestResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, id);
    }

    private long reversalsOf(String transactionId) {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_transactions WHERE reverses_transaction_id = ?::uuid",
                Long.class, transactionId);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }
}

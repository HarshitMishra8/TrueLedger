package com.trueledger.integration;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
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

/**
 * Deposits, withdrawals, transfers and statements end to end: HTTP -> services ->
 * LedgerEngine -> PostgreSQL 18, with the ledger invariants asserted after each test.
 */
@AutoConfigureMockMvc
class MoneyMovementIT extends AbstractIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired JdbcTemplate jdbc;
    MockMvcTester mvc;

    private UUID cash;
    private UUID riya;
    private UUID arjun;

    @BeforeEach
    void setUp() throws Exception {
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, TestUsers.customer(jdbc)));
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
        riya = openAccount();
        arjun = openAccount();
    }

    // ------------------------------------------------------------------ happy path

    @Test
    void depositWithdrawAndTransferMoveMoneyCorrectly() throws Exception {
        long cashBefore = dbBalance(cash);

        MvcTestResult deposit = post("/api/v1/deposits", deposit(riya, "1000.00"));
        assertThat(deposit).hasStatus(HttpStatus.CREATED);
        assertThat(post("/api/v1/withdrawals", deposit(riya, "200.00"))).hasStatus(HttpStatus.CREATED);
        assertThat(post("/api/v1/transfers", transfer(riya, arjun, "300.00"))).hasStatus(HttpStatus.CREATED);

        assertThat(apiBalance(riya)).isEqualTo("500.00");   // 1000 - 200 - 300
        assertThat(apiBalance(arjun)).isEqualTo("300.00");
        assertThat(dbBalance(cash)).isEqualTo(cashBefore + 80_000); // +1000 in, -200 out

        // The Location header leads to the same transaction the POST returned.
        String location = deposit.getResponse().getHeader("Location");
        assertThat(mvc.get().uri(location)).hasStatusOk()
                .bodyJson().isStrictlyEqualTo(deposit.getResponse().getContentAsString());

        LedgerInvariants.assertHold(jdbc, List.of(cash, riya, arjun));
    }

    @Test
    void transactionResponseNeverRevealsBalances() throws Exception {
        post("/api/v1/deposits", deposit(riya, "50.00"));
        MvcTestResult transfer = post("/api/v1/transfers", transfer(riya, arjun, "10.00"));

        assertThat(transfer).hasStatus(HttpStatus.CREATED);
        assertThat(transfer.getResponse().getContentAsString()).doesNotContainIgnoringCase("balance");
    }

    @Test
    void largestAllowedAmountWorksAndOnePaisaMoreIsRejected() {
        assertThat(post("/api/v1/deposits", deposit(riya, "1000000.00"))).hasStatus(HttpStatus.CREATED);
        assertProblem(post("/api/v1/deposits", deposit(riya, "1000000.01")),
                HttpStatus.UNPROCESSABLE_CONTENT, "AMOUNT_LIMIT_EXCEEDED");

        assertThat(apiBalance(riya)).isEqualTo("1000000.00");
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    // ------------------------------------------------------------------ rejected: nothing changes

    @Test
    void withdrawingMoreThanTheBalanceIsRejectedAndChangesNothing() {
        post("/api/v1/deposits", deposit(riya, "100.00"));
        long transactionsBefore = count("ledger_transactions");

        assertProblem(post("/api/v1/withdrawals", deposit(riya, "100.01")),
                HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS");
        assertProblem(post("/api/v1/transfers", transfer(riya, arjun, "100.01")),
                HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS");

        assertThat(count("ledger_transactions")).isEqualTo(transactionsBefore);
        assertThat(apiBalance(riya)).isEqualTo("100.00");
        assertThat(apiBalance(arjun)).isEqualTo("0.00");
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya, arjun));
    }

    @Test
    void canWithdrawTheExactBalance() {
        post("/api/v1/deposits", deposit(riya, "100.00"));

        assertThat(post("/api/v1/withdrawals", deposit(riya, "100.00"))).hasStatus(HttpStatus.CREATED);
        assertThat(apiBalance(riya)).isEqualTo("0.00");
    }

    @Test
    void frozenAccountCanNeitherSendNorReceive() {
        post("/api/v1/deposits", deposit(riya, "100.00"));
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", riya);

        assertProblem(post("/api/v1/deposits", deposit(riya, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ACTIVE");
        assertProblem(post("/api/v1/withdrawals", deposit(riya, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ACTIVE");
        assertProblem(post("/api/v1/transfers", transfer(riya, arjun, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ACTIVE");
        assertProblem(post("/api/v1/transfers", transfer(arjun, riya, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ACTIVE");
        assertThat(apiBalance(riya)).isEqualTo("100.00");
    }

    @Test
    void systemCashCannotBeUsedAsACustomerAccount() {
        post("/api/v1/deposits", deposit(riya, "100.00"));

        // Customer: SYSTEM_CASH is not theirs, so as a SOURCE it does not exist for them (404).
        assertProblem(post("/api/v1/deposits", deposit(cash, "1.00")), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertProblem(post("/api/v1/withdrawals", deposit(cash, "1.00")), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertProblem(post("/api/v1/transfers", transfer(cash, riya, "1.00")), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        // As a DESTINATION it is visible (any account may receive), but not eligible.
        assertProblem(post("/api/v1/transfers", transfer(riya, cash, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ELIGIBLE");

        // Admin may touch any account, and the M5 eligibility rule still stops every one of these.
        MockMvcTester customerMvc = mvc;
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, TestUsers.admin(jdbc)));
        try {
            assertProblem(post("/api/v1/deposits", deposit(cash, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ELIGIBLE");
            assertProblem(post("/api/v1/withdrawals", deposit(cash, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ELIGIBLE");
            assertProblem(post("/api/v1/transfers", transfer(riya, cash, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ELIGIBLE");
            assertProblem(post("/api/v1/transfers", transfer(cash, riya, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ELIGIBLE");
        } finally {
            mvc = customerMvc;
        }
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    @Test
    void unknownAccountsAre404AndSameAccountIs422() {
        UUID ghost = UUID.randomUUID();

        assertProblem(post("/api/v1/deposits", deposit(ghost, "1.00")), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertProblem(post("/api/v1/transfers", transfer(riya, ghost, "1.00")), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertProblem(post("/api/v1/transfers", transfer(riya, riya, "1.00")), HttpStatus.UNPROCESSABLE_CONTENT, "SAME_ACCOUNT_TRANSFER");
    }

    @Test
    void amountRulesAreEnforcedInTheRealApplicationContext() {
        // Strict JSON (JacksonConfig) is active in the full app, not only in slice tests.
        assertProblem(post("/api/v1/deposits", "{\"accountId\":\"" + riya + "\",\"amount\":500.00}"),
                HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
        assertProblem(post("/api/v1/deposits", deposit(riya, "1.005")), HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
        assertProblem(post("/api/v1/deposits", deposit(riya, "0.00")), HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
        assertProblem(post("/api/v1/deposits", deposit(riya, "-5")), HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
        assertThat(apiBalance(riya)).isEqualTo("0.00");
    }

    // ------------------------------------------------------------------ statement

    @Test
    void statementIsNewestFirstWithKeysetPagination() {
        for (int rupees = 1; rupees <= 5; rupees++) {
            post("/api/v1/deposits", deposit(riya, rupees + ".00"));
        }

        List<String> amounts = new ArrayList<>();
        List<String> balances = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            String uri = "/api/v1/accounts/" + riya + "/transactions?limit=2" + (cursor == null ? "" : "&before=" + cursor);
            String body = bodyOf(mvc.get().uri(uri).exchange());
            amounts.addAll(JsonPath.read(body, "$.items[*].amount"));
            balances.addAll(JsonPath.read(body, "$.items[*].balanceAfter"));
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3); // 2 + 2 + 1
        assertThat(amounts).containsExactly("5.00", "4.00", "3.00", "2.00", "1.00");
        assertThat(balances).containsExactly("15.00", "10.00", "6.00", "3.00", "1.00");
    }

    @Test
    void statementOfAnUnknownAccountIs404AndOfANewAccountIsEmpty() {
        assertProblem(mvc.get().uri("/api/v1/accounts/{id}/transactions", UUID.randomUUID()).exchange(),
                HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertThat(mvc.get().uri("/api/v1/accounts/{id}/transactions", arjun)).hasStatusOk()
                .bodyJson().extractingPath("$.items").asArray().isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    private UUID openAccount() throws Exception {
        MvcTestResult r = post("/api/v1/accounts", "{\"currency\":\"INR\"}");
        return UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.id"));
    }

    /** Every call is a NEW operation, so it gets a fresh Idempotency-Key (ignored by /accounts). */
    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static String deposit(UUID accountId, String amount) {
        return "{\"accountId\":\"" + accountId + "\",\"amount\":\"" + amount + "\"}";
    }

    private static String transfer(UUID from, UUID to, String amount) {
        return "{\"fromAccountId\":\"" + from + "\",\"toAccountId\":\"" + to + "\",\"amount\":\"" + amount + "\"}";
    }

    private String apiBalance(UUID accountId) {
        return JsonPath.read(bodyOf(mvc.get().uri("/api/v1/accounts/{id}/balance", accountId).exchange()), "$.balance");
    }

    private static String bodyOf(MvcTestResult result) {
        try {
            assertThat(result).hasStatusOk();
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long dbBalance(UUID accountId) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, accountId);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
    }
}

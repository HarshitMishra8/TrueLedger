package com.trueledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.LedgerInvariants;
import com.trueledger.support.TestUsers;

/**
 * Ownership over real HTTP: two customers (Riya, Arjun) and an admin. Someone else's account or
 * transaction must look exactly like one that does not exist (404), and no money may move.
 */
class AuthorizationIT extends AbstractIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired JdbcTemplate jdbc;

    private Actor riya;
    private Actor arjun;
    private MockMvcTester asRiya;
    private MockMvcTester asArjun;
    private MockMvcTester asAdmin;
    private UUID riyaAccount;
    private UUID arjunAccount;

    @BeforeEach
    void twoCustomersWithMoney() throws Exception {
        riya = TestUsers.customer(jdbc);
        arjun = TestUsers.customer(jdbc);
        asRiya = TestUsers.mvcAs(context, TestUsers.bearer(tokens, riya));
        asArjun = TestUsers.mvcAs(context, TestUsers.bearer(tokens, arjun));
        asAdmin = TestUsers.mvcAs(context, TestUsers.bearer(tokens, TestUsers.admin(jdbc)));
        riyaAccount = open(asRiya);
        arjunAccount = open(asArjun);
        assertThat(post(asRiya, "/api/v1/deposits", deposit(riyaAccount, "1000.00"))).hasStatus(HttpStatus.CREATED);
        assertThat(post(asArjun, "/api/v1/deposits", deposit(arjunAccount, "50.00"))).hasStatus(HttpStatus.CREATED);
    }

    @Test
    void someoneElsesAccountLooksExactlyLikeAMissingOne() throws Exception {
        MvcTestResult foreign = asArjun.get().uri("/api/v1/accounts/{id}", riyaAccount).exchange();
        MvcTestResult missing = asArjun.get().uri("/api/v1/accounts/{id}", UUID.randomUUID()).exchange();

        assertThat(foreign).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(missing).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(shape(foreign)).isEqualTo(shape(missing)); // same body apart from the ids
        assertThat(asArjun.get().uri("/api/v1/accounts/{id}/balance", riyaAccount)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(asArjun.get().uri("/api/v1/accounts/{id}/transactions", riyaAccount)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void cannotMoveMoneyOutOfOrIntoSomeoneElsesAccountExceptAsATransferDestination() {
        assertThat(post(asArjun, "/api/v1/withdrawals", deposit(riyaAccount, "100.00"))).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(post(asArjun, "/api/v1/transfers", transfer(riyaAccount, arjunAccount, "100.00")))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(post(asArjun, "/api/v1/deposits", deposit(riyaAccount, "100.00"))).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(balance(riyaAccount)).isEqualTo(100_000L); // untouched

        // Paying someone is allowed: only the SOURCE must be yours.
        assertThat(post(asArjun, "/api/v1/transfers", transfer(arjunAccount, riyaAccount, "20.00")))
                .hasStatus(HttpStatus.CREATED);
        assertThat(balance(riyaAccount)).isEqualTo(102_000L);
        assertThat(balance(arjunAccount)).isEqualTo(3_000L);
        LedgerInvariants.assertHold(jdbc, List.of(riyaAccount, arjunAccount));
    }

    @Test
    void transactionsAreVisibleOnlyToTheAccountsTheyTouch() throws Exception {
        String riyaDeposit = txnId(post(asRiya, "/api/v1/deposits", deposit(riyaAccount, "1.00")));
        String payment = txnId(post(asArjun, "/api/v1/transfers", transfer(arjunAccount, riyaAccount, "1.00")));

        assertThat(asRiya.get().uri("/api/v1/transactions/{id}", riyaDeposit)).hasStatusOk();
        assertThat(asArjun.get().uri("/api/v1/transactions/{id}", riyaDeposit)).hasStatus(HttpStatus.NOT_FOUND);
        // A transfer touches both accounts, so both parties may see it.
        assertThat(asRiya.get().uri("/api/v1/transactions/{id}", payment)).hasStatusOk();
        assertThat(asArjun.get().uri("/api/v1/transactions/{id}", payment)).hasStatusOk();
        assertThat(asAdmin.get().uri("/api/v1/transactions/{id}", riyaDeposit)).hasStatusOk();
    }

    @Test
    void adminCanActOnAnyAccount() {
        assertThat(asAdmin.get().uri("/api/v1/accounts/{id}", riyaAccount)).hasStatusOk();
        assertThat(post(asAdmin, "/api/v1/withdrawals", deposit(riyaAccount, "10.00"))).hasStatus(HttpStatus.CREATED);
        assertThat(balance(riyaAccount)).isEqualTo(99_000L);
    }

    @Test
    void ledgerRecordsWhoDidItAndKeysAreScopedPerUser() throws Exception {
        String sharedKey = "same-key-" + UUID.randomUUID();
        MvcTestResult byRiya = asRiya.post().uri("/api/v1/deposits").header("Idempotency-Key", sharedKey)
                .contentType(MediaType.APPLICATION_JSON).content(deposit(riyaAccount, "1.00")).exchange();
        MvcTestResult byArjun = asArjun.post().uri("/api/v1/deposits").header("Idempotency-Key", sharedKey)
                .contentType(MediaType.APPLICATION_JSON).content(deposit(arjunAccount, "1.00")).exchange();

        // Same key, different users: two independent operations, neither is a replay of the other.
        assertThat(byRiya).headers().hasValue("Idempotent-Replayed", "false");
        assertThat(byArjun).headers().hasValue("Idempotent-Replayed", "false");
        assertThat(initiatedBy(txnId(byRiya))).isEqualTo(riya.userId());
        assertThat(initiatedBy(txnId(byArjun))).isEqualTo(arjun.userId());
    }

    // ------------------------------------------------------------------ helpers

    private UUID open(MockMvcTester mvc) throws Exception {
        MvcTestResult created = mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"INR\"}").exchange();
        return UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
    }

    private static MvcTestResult post(MockMvcTester mvc, String uri, String json) {
        return mvc.post().uri(uri).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static String deposit(UUID account, String amount) {
        return "{\"accountId\":\"" + account + "\",\"amount\":\"" + amount + "\"}";
    }

    private static String transfer(UUID from, UUID to, String amount) {
        return "{\"fromAccountId\":\"" + from + "\",\"toAccountId\":\"" + to + "\",\"amount\":\"" + amount + "\"}";
    }

    private static String txnId(MvcTestResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    /** Problem body without anything request-specific (ids in detail/instance). */
    private static String shape(MvcTestResult result) throws Exception {
        return result.getResponse().getContentAsString().replaceAll("[0-9a-f]{8}-[0-9a-f-]{27}", "<id>");
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, id);
    }

    private UUID initiatedBy(String transactionId) {
        return jdbc.queryForObject("SELECT initiated_by FROM ledger_transactions WHERE id = ?::uuid", UUID.class, transactionId);
    }
}

package com.trueledger.integration;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.jayway.jsonpath.JsonPath;
import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountNumber;
import com.trueledger.account.service.AccountService;

/**
 * End-to-end account API against a real PostgreSQL 18: HTTP -> controller -> service ->
 * Hibernate -> DB (as the least-privileged app role) and back.
 */
@AutoConfigureMockMvc
class AccountApiIT extends AbstractIntegrationTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    TokenService tokens;

    MockMvcTester mvc;
    Actor customer;

    @org.junit.jupiter.api.BeforeEach
    void loggedInCustomer() {
        customer = TestUsers.customer(jdbc);
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, customer));
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AccountService accountService;

    @Test
    void openedAccountIsPersistedAndReadableThroughTheApi() throws Exception {
        MvcTestResult created = mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"INR\"}").exchange();

        assertThat(created).hasStatus(HttpStatus.CREATED);
        String body = created.getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");
        String accountNumber = JsonPath.read(body, "$.accountNumber");
        assertThat(created).headers().hasValue("Location", "http://localhost/api/v1/accounts/" + id);
        assertThat(AccountNumber.isValid(accountNumber)).isTrue();
        assertThat(UUID.fromString(id).version()).isEqualTo(7); // time-ordered UUIDv7

        // What the database actually stored (read via the app role).
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT account_number, owner_user_id, type, currency, status, overdraft_allowed, balance "
                        + "FROM accounts WHERE id = ?::uuid", id);
        assertThat(row)
                .containsEntry("account_number", accountNumber)
                .containsEntry("owner_user_id", customer.userId()) // the caller owns it
                .containsEntry("type", "LIABILITY")
                .containsEntry("currency", "INR")
                .containsEntry("status", "ACTIVE")
                .containsEntry("overdraft_allowed", false)
                .containsEntry("balance", 0L);

        // GET returns exactly what POST returned (incl. microsecond-precision createdAt).
        assertThat(mvc.get().uri("/api/v1/accounts/{id}", id))
                .hasStatusOk()
                .bodyJson().isStrictlyEqualTo(body);

        assertThat(mvc.get().uri("/api/v1/accounts/{id}/balance", id))
                .hasStatusOk()
                .bodyJson().isStrictlyEqualTo(
                        "{\"accountId\":\"" + id + "\",\"currency\":\"INR\",\"balance\":\"0.00\"}");
    }

    @Test
    void unknownAccountIs404() {
        assertThat(mvc.get().uri("/api/v1/accounts/{id}", UUID.randomUUID()))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_FOUND");
    }

    @Test
    void unsupportedCurrencyIs422AndStoresNothing() {
        long before = countAccounts();

        assertThat(mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"USD\"}"))
                .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                .bodyJson().extractingPath("$.code").isEqualTo("UNSUPPORTED_CURRENCY");

        assertThat(countAccounts()).isEqualTo(before);
    }

    @Test
    void systemCashIsHiddenFromCustomersButReadableByAdmins() {
        UUID systemCashId = jdbc.queryForObject(
                "SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);

        assertThat(mvc.get().uri("/api/v1/accounts/{id}", systemCashId))
                .hasStatus(HttpStatus.NOT_FOUND); // not "forbidden": no hint that it exists
        MockMvcTester admin = TestUsers.mvcAs(context, TestUsers.bearer(tokens, TestUsers.admin(jdbc)));
        assertThat(admin.get().uri("/api/v1/accounts/{id}", systemCashId))
                .hasStatusOk()
                .bodyJson().extractingPath("$.type").isEqualTo("ASSET");
    }

    @Test
    void concurrentOpeningsAlwaysGetDistinctValidAccountNumbers() throws Exception {
        int threads = 30;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            List<Future<Account>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await(); // all threads hit the service at the same moment
                    return accountService.openCustomerAccount(customer.userId(), "INR");
                }));
            }
            startGate.countDown();

            Set<String> numbers = new HashSet<>();
            for (Future<Account> f : futures) {
                numbers.add(f.get(30, TimeUnit.SECONDS).getAccountNumber());
            }
            assertThat(numbers).hasSize(threads).allMatch(AccountNumber::isValid);
        } finally {
            pool.shutdownNow();
        }
    }

    private long countAccounts() {
        return jdbc.queryForObject("SELECT count(*) FROM accounts", Long.class);
    }
}

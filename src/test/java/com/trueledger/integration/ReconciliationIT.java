package com.trueledger.integration;

import org.springframework.web.context.WebApplicationContext;
import com.trueledger.common.user.Actor;
import com.trueledger.security.service.TokenService;
import com.trueledger.support.TestUsers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.trueledger.account.service.AccountService;
import com.trueledger.reconciliation.checks.AccountBalanceCheck;
import com.trueledger.reconciliation.checks.BalanceAfterChainCheck;
import com.trueledger.reconciliation.checks.GlobalDebitsCreditsCheck;
import com.trueledger.reconciliation.checks.IdempotencyKeyCheck;
import com.trueledger.reconciliation.checks.MinimumEntriesCheck;
import com.trueledger.reconciliation.checks.ReconciliationCheck;
import com.trueledger.reconciliation.checks.TransactionBalancedCheck;
import com.trueledger.reconciliation.domain.Discrepancy;
import com.trueledger.reconciliation.domain.ReconciliationReport;
import com.trueledger.reconciliation.domain.ReportStatus;
import com.trueledger.reconciliation.scheduler.ReconciliationScheduler;
import com.trueledger.reconciliation.service.ReconciliationService;
import com.trueledger.transfer.service.MoneyMovementService;
import com.trueledger.transfer.service.RequestMeta;
import com.trueledger.transfer.service.ReversalService;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Reconciliation against its OWN fresh database (trueledger_recon, same container).
 *
 * <p>Why not the shared test database: LedgerDbInvariantsIT deliberately commits raw-SQL ledger
 * rows that bypass the app (balance_after = 0, no cached-balance update). Reconciliation correctly
 * reports those, so "a clean ledger passes" can only be asserted where the app is the only writer.
 *
 * <p>Corruption is injected by the superuser with {@code session_replication_role = replica}
 * (disables the immutability and balance triggers, like pg_restore does), inside a transaction
 * that is ROLLED BACK, and the check runs on that same connection: exact assertions, and the
 * database stays clean for the next test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "trueledger.reconciliation.max-discrepancies-per-check=3")
class ReconciliationIT { // deliberately NOT extends AbstractIntegrationTest: see registerDatabase

    private static final String RECON_DB = "trueledger_recon";
    private static final PostgreSQLContainer POSTGRES = AbstractIntegrationTest.POSTGRES; // same container
    private static final String RECON_URL = POSTGRES.getJdbcUrl().replaceFirst("/trueledger(\\?|$)", "/" + RECON_DB + "$1");
    private static final RequestMeta NO_META = RequestMeta.system();
    /** 6 real checks + the test probe. */
    private static final int CHECKS = 7;

    static {
        // Same setup as docker/postgres/init/01-roles.sh, for a second database (roles are cluster-wide).
        try (Connection c = superuser(POSTGRES.getJdbcUrl()); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + RECON_DB + " OWNER " + AbstractIntegrationTest.OWNER_USER);
            st.execute("REVOKE ALL ON DATABASE " + RECON_DB + " FROM PUBLIC");
            st.execute("GRANT CONNECT ON DATABASE " + RECON_DB + " TO " + AbstractIntegrationTest.APP_USER);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void reconDatabase(DynamicPropertyRegistry registry) {
        AbstractIntegrationTest.registerDatabase(registry, RECON_URL); // Flyway follows the datasource URL
    }

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    MockMvcTester mvc;
    Actor owner;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReconciliationService reconciliation;
    @Autowired ReconciliationScheduler scheduler;
    @Autowired AccountService accounts;
    @Autowired MoneyMovementService money;
    @Autowired ReversalService reversals;
    @Autowired MeterRegistry meters;
    @Autowired PlatformTransactionManager txManager;

    @Autowired TransactionBalancedCheck balancedCheck;
    @Autowired MinimumEntriesCheck minEntriesCheck;
    @Autowired AccountBalanceCheck accountBalanceCheck;
    @Autowired GlobalDebitsCreditsCheck globalCheck;
    @Autowired IdempotencyKeyCheck idempotencyCheck;
    @Autowired BalanceAfterChainCheck chainCheck;

    private UUID riya;
    private UUID arjun;

    @BeforeEach
    void ledgerWithRealActivity() throws Exception {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo(RECON_DB);
        Actor admin = TestUsers.admin(jdbc);
        owner = admin;
        mvc = TestUsers.mvcAs(context, TestUsers.bearer(tokens, admin));
        riya = accounts.openCustomerAccount(owner.userId(), "INR").getId();
        arjun = accounts.openCustomerAccount(owner.userId(), "INR").getId();
        money.deposit(riya, "1000.00", null, NO_META);
        money.transfer(riya, arjun, "300.00", null, NO_META);
        UUID withdrawal = money.withdraw(arjun, "50.00", null, NO_META).transaction().getId();
        reversals.reverse(withdrawal, null, NO_META);
        // Through the API too, so ledger_transactions has real idempotency keys and users.
        mvc.post().uri("/api/v1/deposits").header("Idempotency-Key", "k-" + UUID.randomUUID())
                .contentType("application/json").content("{\"accountId\":\"" + riya + "\",\"amount\":\"1.00\"}").exchange();
    }

    @AfterEach
    void resetProbe() {
        ProbeCheck.fail = false;
    }

    // ------------------------------------------------------------------ end to end

    @Test
    void cleanLedgerPassesAndTheReportIsStoredAndReadable() throws Exception {
        MvcTestResult run = mvc.post().uri("/api/v1/reconciliation/runs").exchange();

        assertThat(run).hasStatus(HttpStatus.CREATED);
        assertThat(run).bodyJson().extractingPath("$.status").isEqualTo("PASSED");
        assertThat(run).bodyJson().extractingPath("$.checksRun").isEqualTo(CHECKS);
        assertThat(run).bodyJson().extractingPath("$.discrepancyCount").isEqualTo(0);
        assertThat(run).bodyJson().extractingPath("$.finishedAt").isNotNull();
        String location = run.getResponse().getHeader("Location");

        assertThat(mvc.get().uri(location)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("PASSED");
        String id = location.substring(location.lastIndexOf('/') + 1);
        assertThat(mvc.get().uri("/api/v1/reconciliation/reports?limit=1"))
                .bodyJson().extractingPath("$[0].id").isEqualTo(id);
    }

    @Test
    void allChecksRunInOneReadOnlyRepeatableReadSnapshot() {
        reconciliation.run("test");

        assertThat(ProbeCheck.isolation).isEqualTo("repeatable read");
        assertThat(ProbeCheck.readOnly).isEqualTo("on");
    }

    @Test
    void tamperedCachedBalanceFailsTheRunAndIsCounted() {
        double failedBefore = meters.counter("trueledger.reconciliation.runs", "status", "FAILED").count();
        // The app role may UPDATE accounts (it must, to post), so this needs no trigger bypass.
        jdbc.update("UPDATE accounts SET balance = balance + 1 WHERE id = ?", riya);
        try {
            ReconciliationReport report = reconciliation.run("test");

            assertThat(report.getStatus()).isEqualTo(ReportStatus.FAILED);
            assertThat(report.getChecksRun()).isEqualTo(CHECKS);
            assertThat(report.getDiscrepancyCount()).isEqualTo(1);
            assertThat(report.getDiscrepancies())
                    .contains(AccountBalanceCheck.NAME, riya.toString(), "\"cachedBalance\":70101");
            assertThat(meters.counter("trueledger.reconciliation.runs", "status", "FAILED").count())
                    .isEqualTo(failedBefore + 1);
        } finally {
            jdbc.update("UPDATE accounts SET balance = balance - 1 WHERE id = ?", riya);
        }
    }

    @Test
    void crashingCheckMakesTheRunErrorWithoutLeakingSql() throws Exception {
        ProbeCheck.fail = true;

        MvcTestResult run = mvc.post().uri("/api/v1/reconciliation/runs").exchange();

        assertThat(run).bodyJson().extractingPath("$.status").isEqualTo("ERROR");
        assertThat(run).bodyJson().extractingPath("$.checksRun").isEqualTo(CHECKS - 1);
        assertThat(run).bodyJson().extractingPath("$.discrepancies[0].check").isEqualTo(ProbeCheck.NAME);
        assertThat(run).bodyJson().extractingPath("$.discrepancies[0].resourceType").isEqualTo("CHECK");
        assertThat(run.getResponse().getContentAsString()).doesNotContain("division", "SELECT");
    }

    @Test
    void discrepanciesAreCappedPerCheckWithATruncationNote() {
        List<UUID> tampered = List.of(open(), open(), open(), open(), open());
        tampered.forEach(id -> jdbc.update("UPDATE accounts SET balance = balance + 1 WHERE id = ?", id));
        try {
            ReconciliationReport report = reconciliation.run("test");

            assertThat(report.getStatus()).isEqualTo(ReportStatus.FAILED);
            assertThat(report.getDiscrepancyCount()).isEqualTo(4); // 3 kept (cap) + 1 truncation note
            assertThat(report.getDiscrepancies()).contains("TRUNCATED", "only the first 3");
        } finally {
            tampered.forEach(id -> jdbc.update("UPDATE accounts SET balance = balance - 1 WHERE id = ?", id));
        }
    }

    @Test
    void schedulerRunIsAttributedToTheScheduler() {
        scheduler.nightlyRun();

        assertThat(reconciliation.latest(1)).singleElement().satisfies(r -> {
            assertThat(r.getTriggeredBy()).isEqualTo(ReconciliationService.SCHEDULER);
            assertThat(r.getStatus()).isEqualTo(ReportStatus.PASSED);
        });
    }

    @Test
    void runRefusesToJoinACallersTransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(txManager).executeWithoutResult(s -> reconciliation.run("test")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unknownReportIs404() {
        assertThat(mvc.get().uri("/api/v1/reconciliation/reports/{id}", UUID.randomUUID()))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.code").isEqualTo("RECONCILIATION_REPORT_NOT_FOUND");
    }

    // ------------------------------------------------------------------ each check vs. planted corruption

    @Test
    void everyCheckIsEmptyOnTheCleanLedger() {
        for (ReconciliationCheck check : realChecks()) {
            assertThat(check.run(jdbc, 10)).as(check.name()).isEmpty();
        }
    }

    @Test
    void unbalancedTransactionIsFound() {
        corrupted(db -> {
            UUID txn = header(db, "DEPOSIT", null, null, "0 seconds");
            entry(db, txn, riya, "DEBIT", 100);
            entry(db, txn, arjun, "CREDIT", 90);

            assertThat(balancedCheck.run(db, 10)).singleElement().satisfies(d -> {
                assertThat(d.resourceId()).isEqualTo(txn.toString());
                assertThat(d.details()).containsEntry("debits", "100").containsEntry("credits", "90");
            });
            assertThat(globalCheck.run(db, 10)).singleElement()
                    .satisfies(d -> assertThat(d.resourceType()).isEqualTo("LEDGER"));
        });
    }

    @Test
    void transactionsWithZeroOrOneEntryAreFound() {
        corrupted(db -> {
            UUID empty = header(db, "DEPOSIT", null, null, "0 seconds");
            UUID single = header(db, "DEPOSIT", null, null, "0 seconds");
            entry(db, single, riya, "DEBIT", 100);

            assertThat(minEntriesCheck.run(db, 10)).extracting(Discrepancy::resourceId)
                    .containsExactlyInAnyOrder(empty.toString(), single.toString());
            // The per-transaction balance check cannot see the EMPTY one: it has no entries to sum.
            assertThat(balancedCheck.run(db, 10)).extracting(Discrepancy::resourceId).containsExactly(single.toString());
        });
    }

    @Test
    void cachedBalanceDriftIsFoundWithTheNumbers() {
        corrupted(db -> {
            db.update("UPDATE accounts SET balance = balance - 1 WHERE id = ?", arjun);

            assertThat(accountBalanceCheck.run(db, 10)).singleElement().satisfies(d -> {
                assertThat(d.resourceId()).isEqualTo(arjun.toString());
                assertThat(d.details()).containsEntry("cachedBalance", 29_999L).containsEntry("sumOfEntries", "30000");
            });
        });
    }

    @Test
    void systemCashUsesDebitNormalSigns() {
        corrupted(db -> {
            // SYSTEM_CASH is an ASSET: +₹1,001 from deposits, so its cached balance must be +100100 paise.
            // Flip it to the credit-normal sign: only a correct DEBIT/CREDIT sign rule notices.
            db.update("UPDATE accounts SET overdraft_allowed = true, balance = -balance WHERE account_number = 'SYSTEM_CASH'");

            assertThat(accountBalanceCheck.run(db, 10)).singleElement()
                    .satisfies(d -> assertThat(d.details()).containsEntry("accountNumber", "SYSTEM_CASH"));
        });
    }

    @Test
    void sameIdempotencyKeyTwiceWithin24hIsFoundButReuseAfterExpiryIsNot() {
        corrupted(db -> {
            UUID user = db.queryForObject("SELECT ?::uuid", UUID.class, owner.userId());
            header(db, "DEPOSIT", "dup-key", user, "1 hour");
            UUID duplicate = header(db, "DEPOSIT", "dup-key", user, "0 seconds");
            header(db, "DEPOSIT", "reused-key", user, "2 days");
            header(db, "DEPOSIT", "reused-key", user, "0 seconds"); // legal: the first one expired

            assertThat(idempotencyCheck.run(db, 10)).singleElement().satisfies(d -> {
                assertThat(d.resourceId()).isEqualTo(duplicate.toString());
                assertThat(d.details()).containsEntry("idempotencyKey", "dup-key");
            });
        });
    }

    @Test
    void brokenBalanceAfterChainPointsAtTheFirstBadEntry() {
        corrupted(db -> {
            long firstRiyaEntry = db.queryForObject(
                    "SELECT min(id) FROM ledger_entries WHERE account_id = ?", Long.class, riya);
            db.update("UPDATE ledger_entries SET balance_after = 999 WHERE id = ?", firstRiyaEntry);

            assertThat(chainCheck.run(db, 10)).singleElement().satisfies(d -> {
                assertThat(d.resourceId()).isEqualTo(String.valueOf(firstRiyaEntry));
                assertThat(d.details()).containsEntry("balanceAfter", 999L).containsEntry("runningSum", "100000");
            });
        });
    }

    @Test
    void tamperedHistoricalAmountIsReportedOncePerAccountNotForEveryLaterEntry() {
        corrupted(db -> {
            long firstRiyaEntry = db.queryForObject(
                    "SELECT min(id) FROM ledger_entries WHERE account_id = ?", Long.class, riya);
            db.update("UPDATE ledger_entries SET amount = amount + 1 WHERE id = ?", firstRiyaEntry);

            // Every later Riya entry is now off by 1 too; DISTINCT ON reports only the first.
            assertThat(chainCheck.run(db, 10)).extracting(Discrepancy::resourceId)
                    .containsExactly(String.valueOf(firstRiyaEntry));
            assertThat(accountBalanceCheck.run(db, 10)).extracting(Discrepancy::resourceId).contains(riya.toString());
            assertThat(balancedCheck.run(db, 10)).hasSize(1);
        });
    }

    // ------------------------------------------------------------------ helpers

    private List<ReconciliationCheck> realChecks() {
        return List.of(balancedCheck, minEntriesCheck, accountBalanceCheck, globalCheck, idempotencyCheck, chainCheck);
    }

    private UUID open() {
        return accounts.openCustomerAccount(owner.userId(), "INR").getId();
    }

    /** Runs {@code body} on one superuser connection with triggers disabled, then ROLLS BACK. */
    private static void corrupted(Consumer<JdbcTemplate> body) {
        try (Connection c = superuser(RECON_URL)) {
            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                st.execute("SET LOCAL session_replication_role = replica");
            }
            try {
                body.accept(new JdbcTemplate(new SingleConnectionDataSource(c, true)));
            } finally {
                c.rollback();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static UUID header(JdbcTemplate db, String type, String key, UUID user, String age) {
        return db.queryForObject("INSERT INTO ledger_transactions (type, currency, idempotency_key, initiated_by, created_at) "
                + "VALUES (?, 'INR', ?, ?, now() - ?::interval) RETURNING id", UUID.class, type, key, user, age);
    }

    private static void entry(JdbcTemplate db, UUID txn, UUID account, String direction, long amount) {
        db.update("INSERT INTO ledger_entries (transaction_id, account_id, direction, amount, balance_after) "
                + "VALUES (?, ?, ?, ?, 0)", txn, account, direction, amount);
    }

    private static Connection superuser(String url) throws SQLException {
        return DriverManager.getConnection(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    // ------------------------------------------------------------------ test probe

    @TestConfiguration
    static class ProbeConfig {
        @Bean
        ReconciliationCheck probeCheck() {
            return new ProbeCheck();
        }
    }

    /** Sorted last. Records the transaction it runs in, and can fail like a broken SQL check. */
    static class ProbeCheck implements ReconciliationCheck {
        static final String NAME = "ZZZ_TEST_PROBE";
        static volatile boolean fail;
        static volatile String isolation;
        static volatile String readOnly;

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public List<Discrepancy> run(JdbcTemplate jdbc, int limit) {
            isolation = jdbc.queryForObject("SELECT current_setting('transaction_isolation')", String.class);
            readOnly = jdbc.queryForObject("SELECT current_setting('transaction_read_only')", String.class);
            if (fail) {
                jdbc.queryForObject("SELECT 1 / 0", Integer.class); // real SQL error: aborts the transaction
            }
            return List.of();
        }
    }
}

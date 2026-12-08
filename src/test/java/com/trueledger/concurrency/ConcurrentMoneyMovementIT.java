package com.trueledger.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.trueledger.account.domain.InsufficientFundsException;
import com.trueledger.account.service.AccountService;
import com.trueledger.integration.AbstractIntegrationTest;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.support.ConcurrentRunner;
import com.trueledger.support.ConcurrentRunner.Outcome;
import com.trueledger.support.LedgerInvariants;
import com.trueledger.transfer.service.MoneyMovementService;
import com.trueledger.transfer.service.RequestMeta;

/**
 * Concurrency guarantees of money movement against real PostgreSQL. Each test releases
 * all threads at the same instant, then checks the exact final state AND the ledger
 * invariants (cached balance = sum of entries, global debits = credits, no overdraft).
 */
class ConcurrentMoneyMovementIT extends AbstractIntegrationTest {

    /** Direct service calls in these tests are not HTTP requests: no user, no key. */
    private static final RequestMeta NO_META = RequestMeta.system();

    @Autowired MoneyMovementService money;
    @Autowired AccountService accounts;
    @Autowired JdbcTemplate jdbc;

    private UUID cash;

    @BeforeEach
    void setUp() {
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
    }

    /**
     * THE classic race (CLAUDE.md): ₹1,000 balance, two simultaneous ₹800 withdrawals.
     * Exactly one may succeed. Repeated because a race may not show up on every attempt.
     */
    @RepeatedTest(10)
    void twoConcurrent800WithdrawalsFrom1000_exactlyOneSucceeds() throws Exception {
        UUID riya = accountWith("1000.00");

        List<Outcome<PostedTransaction>> outcomes = ConcurrentRunner.runAtOnce(List.of(
                () -> money.withdraw(riya, "800.00", "race 1", NO_META),
                () -> money.withdraw(riya, "800.00", "race 2", NO_META)));

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertThat(outcomes).filteredOn(o -> !o.succeeded())
                .singleElement()
                .satisfies(o -> assertThat(o.error()).isInstanceOf(InsufficientFundsException.class));
        assertThat(balance(riya)).isEqualTo(20_000L); // ₹200.00
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    /** ₹1,000 and fifty simultaneous ₹100 withdrawals: exactly ten succeed, balance ends at 0. */
    @Test
    void fiftyConcurrentWithdrawalsNeverOverdraw() throws Exception {
        UUID riya = accountWith("1000.00");

        List<Callable<PostedTransaction>> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            tasks.add(() -> money.withdraw(riya, "100.00", null, NO_META));
        }
        List<Outcome<PostedTransaction>> outcomes = ConcurrentRunner.runAtOnce(tasks);

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(10);
        assertThat(outcomes).filteredOn(o -> !o.succeeded())
                .allSatisfy(o -> assertThat(o.error()).isInstanceOf(InsufficientFundsException.class));
        assertThat(balance(riya)).isZero();
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    /**
     * 60 simultaneous transfers in OPPOSITE directions (A to B and B to A). Without a global
     * lock order this deadlocks; with ORDER BY id every transaction locks the same row first.
     */
    @Test
    void opposingTransfersNeitherDeadlockNorLoseMoney() throws Exception {
        UUID a = accountWith("10000.00");
        UUID b = accountWith("10000.00");

        List<Callable<PostedTransaction>> tasks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            tasks.add(() -> money.transfer(a, b, "10.00", "A->B", NO_META));
            tasks.add(() -> money.transfer(b, a, "7.00", "B->A", NO_META));
        }
        List<Outcome<PostedTransaction>> outcomes = ConcurrentRunner.runAtOnce(tasks);

        assertThat(outcomes).as("errors: %s", outcomes.stream().filter(o -> !o.succeeded()).map(Outcome::error).toList())
                .allMatch(Outcome::succeeded); // no deadlock victims, no lock timeouts
        // Exact result: A sends 30 x ₹10 and receives 30 x ₹7.
        assertThat(balance(a)).isEqualTo(1_000_000L - 30 * 1_000 + 30 * 700);
        assertThat(balance(b)).isEqualTo(1_000_000L + 30 * 1_000 - 30 * 700);
        assertThat(balance(a) + balance(b)).isEqualTo(2_000_000L); // money conserved
        LedgerInvariants.assertHold(jdbc, List.of(a, b));
    }

    /**
     * 50 simultaneous deposits into 50 different accounts. They share ONE row: SYSTEM_CASH
     * (the documented hot row). Its cached balance must match its entries exactly.
     */
    @Test
    void concurrentDepositsKeepTheSharedCashAccountExact() throws Exception {
        long cashBefore = balance(cash);
        List<UUID> customers = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            customers.add(accounts.openCustomerAccount(owner(), "INR").getId());
        }

        List<Callable<PostedTransaction>> tasks = new ArrayList<>();
        for (UUID c : customers) {
            tasks.add(() -> money.deposit(c, "1.00", null, NO_META));
        }
        List<Outcome<PostedTransaction>> outcomes = ConcurrentRunner.runAtOnce(tasks);

        assertThat(outcomes).allMatch(Outcome::succeeded);
        assertThat(balance(cash)).isEqualTo(cashBefore + 50 * 100);
        List<UUID> checked = new ArrayList<>(customers);
        checked.add(cash);
        LedgerInvariants.assertHold(jdbc, checked);
    }

    // ------------------------------------------------------------------ helpers

    private UUID accountWith(String amount) {
        UUID id = accounts.openCustomerAccount(owner(), "INR").getId();
        money.deposit(id, amount, "opening balance", NO_META);
        return id;
    }

    private long balance(UUID accountId) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, accountId);
    }

    /** Any real user: these tests call services as SYSTEM, ownership is covered by AuthorizationIT. */
    private UUID owner() {
        return com.trueledger.support.TestUsers.customer(jdbc).userId();
    }
}

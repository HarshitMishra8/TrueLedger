package com.trueledger.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.trueledger.account.domain.InsufficientFundsException;
import com.trueledger.account.service.AccountService;
import com.trueledger.integration.AbstractIntegrationTest;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.support.ConcurrentRunner;
import com.trueledger.support.ConcurrentRunner.Outcome;
import com.trueledger.support.LedgerInvariants;
import com.trueledger.transfer.domain.ReversalRejectedException;
import com.trueledger.transfer.service.MoneyMovementService;
import com.trueledger.transfer.service.RequestMeta;
import com.trueledger.transfer.service.ReversalService;

/**
 * A transaction must be reversed at most once, even when several reversal requests (different
 * idempotency keys, e.g. two admins clicking at once) arrive at the same instant.
 */
class ConcurrentReversalIT extends AbstractIntegrationTest {

    private static final RequestMeta NO_META = RequestMeta.system();

    @Autowired ReversalService reversals;
    @Autowired MoneyMovementService money;
    @Autowired AccountService accounts;
    @Autowired JdbcTemplate jdbc;

    private UUID cash;

    @BeforeEach
    void setUp() {
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
    }

    @RepeatedTest(5)
    void tenConcurrentReversalsOfOneTransactionSucceedExactlyOnce() throws Exception {
        UUID riya = accounts.openCustomerAccount(owner(), "INR").getId();
        money.deposit(riya, "1000.00", null, NO_META);                     // ₹1,000 so funds are never the limit
        UUID withdrawal = money.withdraw(riya, "100.00", null, NO_META).transaction().getId();

        List<Callable<PostedTransaction>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> reversals.reverse(withdrawal, null, NO_META));
        }
        List<Outcome<PostedTransaction>> outcomes = ConcurrentRunner.runAtOnce(tasks);

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertThat(outcomes).filteredOn(o -> !o.succeeded())
                .as("errors: %s", outcomes.stream().filter(o -> !o.succeeded()).map(Outcome::error).toList())
                .hasSize(9)
                .allSatisfy(o -> assertThat(o.error()).isInstanceOf(ReversalRejectedException.class));
        assertThat(balance(riya)).isEqualTo(100_000L); // ₹100 returned once, not ten times
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_transactions WHERE reverses_transaction_id = ?",
                Long.class, withdrawal)).isEqualTo(1);
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    /**
     * Reversing a ₹500 deposit while Riya withdraws ₹500 at the same moment: whichever locks
     * first wins, the other gets INSUFFICIENT_FUNDS. The account can never go to -₹500.
     */
    @RepeatedTest(5)
    void reversalRacingAWithdrawalNeverOverdraws() throws Exception {
        UUID riya = accounts.openCustomerAccount(owner(), "INR").getId();
        UUID deposit = money.deposit(riya, "500.00", null, NO_META).transaction().getId();

        List<Outcome<PostedTransaction>> outcomes = ConcurrentRunner.runAtOnce(List.of(
                () -> reversals.reverse(deposit, null, NO_META),
                () -> money.withdraw(riya, "500.00", null, NO_META)));

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertThat(outcomes).filteredOn(o -> !o.succeeded()).singleElement()
                .satisfies(o -> assertThat(o.error()).isInstanceOf(InsufficientFundsException.class));
        assertThat(balance(riya)).isZero();
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, id);
    }

    /** Any real user: these tests call services as SYSTEM, ownership is covered by AuthorizationIT. */
    private UUID owner() {
        return com.trueledger.support.TestUsers.customer(jdbc).userId();
    }
}

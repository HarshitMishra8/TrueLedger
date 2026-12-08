package com.trueledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.InsufficientFundsException;
import com.trueledger.account.repository.AccountRepository;
import com.trueledger.account.service.AccountService;
import com.trueledger.common.money.Money;
import com.trueledger.ledger.domain.AppliedPosting;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerInvariantViolationException;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.repository.LedgerEntryRepository;
import com.trueledger.ledger.repository.LedgerTransactionRepository;
import com.trueledger.ledger.service.LedgerService;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.ledger.service.PostingRequest;
import com.trueledger.support.LedgerInvariants;
import com.trueledger.transfer.lock.AccountLocker;

/**
 * LedgerService against real PostgreSQL: what is written, what is rolled back, and that
 * the database still refuses an unbalanced transaction when the engine is bypassed.
 */
class LedgerServiceIT extends AbstractIntegrationTest {

    @Autowired LedgerService ledgerService;
    @Autowired AccountService accountService;
    @Autowired AccountRepository accountRepository;
    @Autowired AccountLocker locker;
    @Autowired LedgerTransactionRepository transactionRepository;
    @Autowired LedgerEntryRepository entryRepository;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    private UUID cash;
    private UUID riya;
    private UUID arjun;

    @BeforeEach
    void setUp() {
        cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = 'SYSTEM_CASH'", UUID.class);
        riya = accountService.openCustomerAccount(owner(), "INR").getId();
        arjun = accountService.openCustomerAccount(owner(), "INR").getId();
    }

    private static Money inr(long paise) {
        return Money.of(paise, "INR");
    }

    /** Runs the posting the way the services do: one transaction, accounts locked inside it. */
    private PostedTransaction post(PostingRequest request, UUID... accountIds) {
        return tx.execute(status -> ledgerService.post(request, locker.lockAll(List.of(accountIds)).values()));
    }

    // ------------------------------------------------------------------ happy paths

    @Test
    void depositWritesHeaderEntriesAndBalancesInOneTransaction() {
        long cashBefore = balance(cash);

        PostedTransaction posted = post(PostingRequest.of(TransactionType.DEPOSIT, "Cash deposit",
                Posting.debit(cash, inr(50_000)), Posting.credit(riya, inr(50_000))), cash, riya);

        UUID txnId = posted.transaction().getId();
        assertThat(txnId.version()).isEqualTo(7);
        assertThat(jdbc.queryForMap("SELECT type, currency, description FROM ledger_transactions WHERE id = ?", txnId))
                .containsEntry("type", "DEPOSIT")
                .containsEntry("currency", "INR")
                .containsEntry("description", "Cash deposit");

        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT account_id, direction, amount, balance_after FROM ledger_entries WHERE transaction_id = ? ORDER BY id",
                txnId);
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0)).containsEntry("account_id", cash).containsEntry("direction", "DEBIT")
                .containsEntry("amount", 50_000L).containsEntry("balance_after", cashBefore + 50_000);
        assertThat(entries.get(1)).containsEntry("account_id", riya).containsEntry("direction", "CREDIT")
                .containsEntry("amount", 50_000L).containsEntry("balance_after", 50_000L);

        assertThat(balance(riya)).isEqualTo(50_000L);
        assertThat(balance(cash)).isEqualTo(cashBefore + 50_000);
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya));
    }

    @Test
    void depositThenTransfersKeepTheBalanceAfterChain() {
        post(PostingRequest.of(TransactionType.DEPOSIT, null,
                Posting.debit(cash, inr(100_000)), Posting.credit(riya, inr(100_000))), cash, riya);
        post(PostingRequest.of(TransactionType.TRANSFER, null,
                Posting.debit(riya, inr(30_000)), Posting.credit(arjun, inr(30_000))), riya, arjun);
        PostedTransaction last = post(PostingRequest.of(TransactionType.TRANSFER, null,
                Posting.debit(arjun, inr(10_000)), Posting.credit(riya, inr(10_000))), arjun, riya);

        // Read back through the repository too.
        List<LedgerEntry> lines = entryRepository.findByTransactionIdOrderByIdAsc(last.transaction().getId());
        assertThat(lines).extracting(e -> e.getBalanceAfter("INR")).containsExactly(inr(20_000), inr(80_000));

        assertThat(balance(riya)).isEqualTo(80_000L);
        assertThat(balance(arjun)).isEqualTo(20_000L);
        LedgerInvariants.assertHold(jdbc, List.of(cash, riya, arjun));
    }

    // ------------------------------------------------------------------ failures leave no trace

    @Test
    void insufficientFundsRollsBackEverything() {
        long transactionsBefore = count("ledger_transactions");

        // Riya has ₹0 and tries to send ₹1.
        assertThatThrownBy(() -> post(PostingRequest.of(TransactionType.TRANSFER, null,
                Posting.debit(riya, inr(100)), Posting.credit(arjun, inr(100))), riya, arjun))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(count("ledger_transactions")).isEqualTo(transactionsBefore);
        assertThat(balance(riya)).isZero();
        assertThat(balance(arjun)).isZero();
        LedgerInvariants.assertHold(jdbc, List.of(riya, arjun));
    }

    @Test
    void unbalancedPostingsAreRejectedBeforeAnythingIsWritten() {
        long entriesBefore = count("ledger_entries");

        assertThatThrownBy(() -> post(PostingRequest.of(TransactionType.DEPOSIT, null,
                Posting.debit(cash, inr(40_000)), Posting.credit(riya, inr(50_000))), cash, riya))
                .isInstanceOf(LedgerInvariantViolationException.class);

        assertThat(count("ledger_entries")).isEqualTo(entriesBefore);
        assertThat(balance(riya)).isZero();
    }

    @Test
    void reversalLinkRulesAreCheckedBeforeWriting() {
        // A REVERSAL must name what it reverses; an ordinary type must not.
        assertThatThrownBy(() -> post(new PostingRequest(TransactionType.REVERSAL,
                List.of(Posting.debit(cash, inr(100)), Posting.credit(riya, inr(100))), null, null, null, null), cash, riya))
                .isInstanceOf(LedgerInvariantViolationException.class);
        assertThat(balance(riya)).isZero(); // balances changed in memory were rolled back
    }

    @Test
    void refusesToRunWithoutTheCallersTransaction() {
        Account r = accountRepository.findById(riya).orElseThrow();
        Account a = accountRepository.findById(arjun).orElseThrow();

        assertThatThrownBy(() -> ledgerService.post(PostingRequest.of(TransactionType.TRANSFER, null,
                Posting.debit(riya, inr(1)), Posting.credit(arjun, inr(1))), List.of(r, a)))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void refusesAccountsThatWereNotWriteLocked() {
        long transactionsBefore = count("ledger_transactions");

        // Loaded inside the transaction, but with a plain (unlocked) read: the balance could
        // be stale by the time we write, so LedgerService must refuse.
        assertThatThrownBy(() -> tx.execute(status -> ledgerService.post(
                PostingRequest.of(TransactionType.DEPOSIT, null,
                        Posting.debit(cash, inr(100)), Posting.credit(riya, inr(100))),
                List.of(accountRepository.findById(cash).orElseThrow(), accountRepository.findById(riya).orElseThrow()))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not write-locked");

        assertThat(count("ledger_transactions")).isEqualTo(transactionsBefore);
    }

    @Test
    void refusesAccountsLoadedOutsideThisTransaction() {
        // Loaded (and committed) in an EARLIER transaction: a detached copy, possibly stale.
        Account detached = accountRepository.findById(riya).orElseThrow();
        Account cashDetached = accountRepository.findById(cash).orElseThrow();

        assertThatThrownBy(() -> tx.execute(status -> ledgerService.post(
                PostingRequest.of(TransactionType.DEPOSIT, null,
                        Posting.debit(cash, inr(100)), Posting.credit(riya, inr(100))),
                List.of(cashDetached, detached))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not managed");
    }

    // ------------------------------------------------------------------ defence in depth

    @Test
    void databaseRejectsAnUnbalancedTransactionEvenWhenTheEngineIsBypassed() {
        long transactionsBefore = count("ledger_transactions");

        // Simulate a future bug: code that writes entries without going through LedgerEngine.
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            LedgerTransaction txn = transactionRepository.save(LedgerTransaction.create(
                    TransactionType.DEPOSIT, "INR", null, null, null, "bypass", java.time.Instant.now()));
            entryRepository.save(LedgerEntry.of(txn.getId(),
                    new AppliedPosting(Posting.credit(riya, inr(100)), inr(100)), java.time.Instant.now()));
            // Flush succeeds (rows are individually valid)...
        }))
                // ...but COMMIT fails: the V2 deferred trigger sees 1 entry, credits without debits.
                .rootCause()
                .isInstanceOf(PSQLException.class)
                .satisfies(e -> assertThat(((PSQLException) e).getSQLState()).isEqualTo("23514"));

        assertThat(count("ledger_transactions")).isEqualTo(transactionsBefore);
    }

    @Test
    void hibernateNeverUpdatesAnImmutableLedgerRow() {
        PostedTransaction posted = post(PostingRequest.of(TransactionType.DEPOSIT, "original",
                Posting.debit(cash, inr(100)), Posting.credit(riya, inr(100))), cash, riya);
        UUID txnId = posted.transaction().getId();

        // Change a managed entity in memory and commit. With @Immutable, Hibernate ignores
        // the change; without it, dirty checking would send an UPDATE (which the DB would
        // then reject with a privilege error).
        tx.executeWithoutResult(status -> {
            LedgerTransaction loaded = transactionRepository.findById(txnId).orElseThrow();
            ReflectionTestUtils.setField(loaded, "description", "tampered");
        });

        assertThat(jdbc.queryForObject("SELECT description FROM ledger_transactions WHERE id = ?", String.class, txnId))
                .isEqualTo("original");
    }

    // ------------------------------------------------------------------ helpers

    private long balance(UUID accountId) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, accountId);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    /** Any real user: these tests call services as SYSTEM, ownership is covered by AuthorizationIT. */
    private UUID owner() {
        return com.trueledger.support.TestUsers.customer(jdbc).userId();
    }
}

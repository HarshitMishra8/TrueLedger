package com.trueledger.unit.ledger;

import static com.trueledger.support.TestAccounts.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.InsufficientFundsException;
import com.trueledger.common.money.Money;
import com.trueledger.ledger.domain.AppliedPosting;
import com.trueledger.ledger.domain.LedgerEngine;
import com.trueledger.ledger.domain.LedgerInvariantViolationException;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.support.TestAccounts;

class LedgerEngineTest {

    private final LedgerEngine engine = new LedgerEngine();

    private static Money inr(long paise) {
        return Money.of(paise, "INR");
    }

    private static Map<UUID, Account> byId(Account... accounts) {
        return Stream.of(accounts).collect(Collectors.toMap(Account::getId, Function.identity()));
    }

    // ------------------------------------------------------------------ happy paths

    @Test
    void depositDebitsCashAndCreditsTheCustomer() {
        Account cash = TestAccounts.systemCash(0);
        Account riya = TestAccounts.customer(0);

        List<AppliedPosting> applied = engine.apply(List.of(
                Posting.debit(cash.getId(), inr(50_000)),
                Posting.credit(riya.getId(), inr(50_000))), byId(cash, riya), NOW);

        // Both balances go UP: cash (asset) received, bank owes Riya (liability).
        assertThat(applied).extracting(AppliedPosting::balanceAfter).containsExactly(inr(50_000), inr(50_000));
        assertThat(cash.getBalance()).isEqualTo(inr(50_000));
        assertThat(riya.getBalance()).isEqualTo(inr(50_000));
    }

    @Test
    void transferMovesMoneyBetweenCustomers() {
        Account a = TestAccounts.customer(100_000);
        Account b = TestAccounts.customer(5_000);

        List<AppliedPosting> applied = engine.apply(List.of(
                Posting.debit(a.getId(), inr(30_000)),
                Posting.credit(b.getId(), inr(30_000))), byId(a, b), NOW);

        assertThat(applied).extracting(AppliedPosting::balanceAfter).containsExactly(inr(70_000), inr(35_000));
    }

    @Test
    void multiLegTransactionBalancesAcrossThreeAccounts() {
        Account a = TestAccounts.customer(100_000);
        Account b = TestAccounts.customer(0);
        Account c = TestAccounts.customer(0);

        engine.apply(List.of(
                Posting.debit(a.getId(), inr(30_000)),
                Posting.credit(b.getId(), inr(10_000)),
                Posting.credit(c.getId(), inr(20_000))), byId(a, b, c), NOW);

        assertThat(List.of(a.getBalance(), b.getBalance(), c.getBalance()))
                .containsExactly(inr(70_000), inr(10_000), inr(20_000));
    }

    // ------------------------------------------------------------------ structural rules

    @Test
    void rejectsFewerThanTwoPostings() {
        Account a = TestAccounts.customer(0);

        assertViolation(() -> engine.apply(List.of(), byId(a), NOW), "at least 2");
        assertViolation(() -> engine.apply(List.of(Posting.credit(a.getId(), inr(100))), byId(a), NOW), "at least 2");
        assertViolation(() -> engine.validate(null), "at least 2");
        assertThat(a.getBalance()).isEqualTo(inr(0));
    }

    @Test
    void rejectsUnbalancedPostingsWithoutTouchingAnyBalance() {
        Account cash = TestAccounts.systemCash(0);
        Account riya = TestAccounts.customer(0);

        // ₹500 credited but only ₹400 debited: ₹100 would be created from nothing.
        assertViolation(() -> engine.apply(List.of(
                Posting.debit(cash.getId(), inr(40_000)),
                Posting.credit(riya.getId(), inr(50_000))), byId(cash, riya), NOW), "Unbalanced");

        assertThat(cash.getBalance()).isEqualTo(inr(0));
        assertThat(riya.getBalance()).isEqualTo(inr(0));
    }

    @Test
    void rejectsTwoDebitsWithNoCredit() {
        Account a = TestAccounts.customer(100_000);
        Account b = TestAccounts.customer(100_000);

        assertViolation(() -> engine.apply(List.of(
                Posting.debit(a.getId(), inr(100)),
                Posting.debit(b.getId(), inr(100))), byId(a, b), NOW), "Unbalanced");
    }

    @Test
    void rejectsMixedCurrencies() {
        Account a = TestAccounts.customer(100_000);
        Account b = TestAccounts.customer(0);

        assertViolation(() -> engine.apply(List.of(
                Posting.debit(a.getId(), inr(100)),
                Posting.credit(b.getId(), Money.of(100, "USD"))), byId(a, b), NOW), "Mixed currencies");
    }

    @Test
    void rejectsTheSameAccountTwiceSoATransferToSelfIsImpossible() {
        Account a = TestAccounts.customer(100_000);

        assertViolation(() -> engine.apply(List.of(
                Posting.debit(a.getId(), inr(100)),
                Posting.credit(a.getId(), inr(100))), byId(a), NOW), "more than once");
    }

    @Test
    void rejectsAnAccountThatWasNotSupplied() {
        Account a = TestAccounts.customer(100_000);
        UUID ghost = UUID.randomUUID();

        assertViolation(() -> engine.apply(List.of(
                Posting.debit(a.getId(), inr(100)),
                Posting.credit(ghost, inr(100))), byId(a), NOW), "not supplied");
        assertThat(a.getBalance()).isEqualTo(inr(100_000)); // checked before any change
    }

    @Test
    void rejectsAPostingInADifferentCurrencyThanItsAccount() {
        Account a = TestAccounts.customer(100_000);
        Account b = TestAccounts.customer(0);
        ReflectionTestUtils.setField(a, "currency", "USD");
        ReflectionTestUtils.setField(b, "currency", "USD");

        assertViolation(() -> engine.apply(List.of(
                Posting.debit(a.getId(), inr(100)),
                Posting.credit(b.getId(), inr(100))), byId(a, b), NOW), "is USD but the posting is INR");
    }

    @Test
    void postingAmountMustBePositive() {
        UUID id = UUID.randomUUID();
        assertViolation(() -> Posting.debit(id, inr(0)), "positive");
        assertViolation(() -> Posting.credit(id, inr(-1)), "positive");
    }

    @Test
    void hugeTotalsOverflowInsteadOfWrapping() {
        Account a = TestAccounts.customer(0);
        Account b = TestAccounts.customer(0);
        Account c = TestAccounts.customer(0);

        assertThatThrownBy(() -> engine.validate(List.of(
                Posting.debit(a.getId(), inr(Long.MAX_VALUE)),
                Posting.debit(b.getId(), inr(1)),
                Posting.credit(c.getId(), inr(Long.MAX_VALUE)))))
                .isInstanceOf(ArithmeticException.class);
    }

    // ------------------------------------------------------------------ business rule

    @Test
    void insufficientFundsStopsTheTransfer() {
        Account a = TestAccounts.customer(100_000); // ₹1,000
        Account b = TestAccounts.customer(0);

        assertThatThrownBy(() -> engine.apply(List.of(
                Posting.debit(a.getId(), inr(100_001)),
                Posting.credit(b.getId(), inr(100_001))), byId(a, b), NOW))
                .isInstanceOf(InsufficientFundsException.class);
        assertThat(a.getBalance()).isEqualTo(inr(100_000));
    }

    private static void assertViolation(Runnable action, String messagePart) {
        assertThatThrownBy(action::run)
                .isInstanceOf(LedgerInvariantViolationException.class)
                .hasMessageContaining(messagePart);
    }
}

package com.trueledger.unit.account;

import static com.trueledger.support.TestAccounts.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.InsufficientFundsException;
import com.trueledger.common.money.Money;
import com.trueledger.support.TestAccounts;

/** Normal-side balance rules and the overdraft guard on {@link Account}. */
class AccountBalanceTest {

    private static Money inr(long paise) {
        return Money.of(paise, "INR");
    }

    @Test
    void creditIncreasesAndDebitDecreasesACustomerLiabilityAccount() {
        Account riya = TestAccounts.customer(0);

        assertThat(riya.credit(inr(50_000), NOW)).isEqualTo(inr(50_000)); // deposit ₹500
        assertThat(riya.debit(inr(20_000), NOW)).isEqualTo(inr(30_000));  // withdraw ₹200
        assertThat(riya.getBalance()).isEqualTo(inr(30_000));
    }

    @Test
    void debitIncreasesAndCreditDecreasesAnAssetAccount() {
        Account cash = TestAccounts.systemCash(0);

        assertThat(cash.debit(inr(50_000), NOW)).isEqualTo(inr(50_000));  // cash received on deposit
        assertThat(cash.credit(inr(20_000), NOW)).isEqualTo(inr(30_000)); // cash paid out on withdrawal
    }

    @Test
    void cannotDebitACustomerBelowZero() {
        Account riya = TestAccounts.customer(100_000); // ₹1,000

        assertThatThrownBy(() -> riya.debit(inr(100_001), NOW))
                .isInstanceOf(InsufficientFundsException.class)
                .hasMessageNotContaining("1000"); // never reveal the balance
        assertThat(riya.getBalance()).isEqualTo(inr(100_000)); // unchanged
    }

    @Test
    void canDebitACustomerToExactlyZero() {
        Account riya = TestAccounts.customer(100_000);

        assertThat(riya.debit(inr(100_000), NOW)).isEqualTo(inr(0));
    }

    @Test
    void cashCannotGoNegativeEither() {
        Account cash = TestAccounts.systemCash(10_000);

        assertThatThrownBy(() -> cash.credit(inr(10_001), NOW)).isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void overdraftAccountMayGoNegative() {
        Account account = TestAccounts.withOverdraft(0);

        assertThat(account.debit(inr(5_000), NOW)).isEqualTo(inr(-5_000));
    }

    @Test
    void rejectsNonPositiveAmounts() {
        Account riya = TestAccounts.customer(0);

        assertThatThrownBy(() -> riya.credit(inr(0), NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> riya.debit(inr(-1), NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAnotherCurrency() {
        Account riya = TestAccounts.customer(0);

        assertThatThrownBy(() -> riya.credit(Money.of(100, "USD"), NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overflowThrowsAndLeavesTheBalanceUntouched() {
        Account riya = TestAccounts.customer(Long.MAX_VALUE);

        assertThatThrownBy(() -> riya.credit(inr(1), NOW)).isInstanceOf(ArithmeticException.class);
        assertThat(riya.getBalance()).isEqualTo(inr(Long.MAX_VALUE));
    }

    @Test
    void updatesUpdatedAtTruncatedToMicroseconds() {
        Account riya = TestAccounts.customer(0);

        riya.credit(inr(1), Instant.parse("2026-12-08T09:00:00.123456789Z"));

        assertThat(riya.getUpdatedAt()).isEqualTo(Instant.parse("2026-12-08T09:00:00.123456Z"));
        assertThat(riya.getCreatedAt()).isEqualTo(NOW); // creation time never changes
    }
}

package com.trueledger.unit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountNumber;
import com.trueledger.account.domain.AccountStatus;
import com.trueledger.account.domain.AccountType;
import com.trueledger.account.domain.UnsupportedCurrencyException;
import com.trueledger.common.error.ErrorCode;
import com.trueledger.common.money.Money;

class AccountTest {

    private static final UUID OWNER = UUID.randomUUID();
    private static final AccountNumber NUMBER = AccountNumber.fromSequence(1);
    private static final Instant NOW = Instant.parse("2026-12-07T10:15:30.123456789Z");

    @Test
    void newCustomerAccountIsAnActiveEmptyLiabilityWithoutOverdraft() {
        Account account = Account.openCustomerAccount(OWNER, NUMBER, "INR", NOW);

        assertThat(account.getAccountNumber()).isEqualTo("TL00000000018");
        assertThat(account.getType()).isEqualTo(AccountType.LIABILITY);
        assertThat(account.getType().isDebitNormal()).isFalse(); // credits increase it
        assertThat(account.getCurrency()).isEqualTo("INR");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.isOverdraftAllowed()).isFalse();
        assertThat(account.getBalance()).isEqualTo(Money.zero("INR"));
        assertThat(account.getOwnerUserId()).isEqualTo(OWNER);
        assertThat(account.getId()).isNull();          // assigned by Hibernate on persist
    }

    @Test
    void timestampsAreTruncatedToPostgresMicrosecondPrecision() {
        Account account = Account.openCustomerAccount(OWNER, NUMBER, "INR", NOW);

        Instant expected = Instant.parse("2026-12-07T10:15:30.123456Z");
        assertThat(account.getCreatedAt()).isEqualTo(expected);
        assertThat(account.getUpdatedAt()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"USD", "EUR", "inr"})
    void rejectsAnyCurrencyOtherThanInr(String currency) {
        assertThatThrownBy(() -> Account.openCustomerAccount(OWNER, NUMBER, currency, NOW))
                .isInstanceOf(UnsupportedCurrencyException.class)
                .satisfies(e -> assertThat(((UnsupportedCurrencyException) e).errorCode())
                        .isEqualTo(ErrorCode.UNSUPPORTED_CURRENCY));
    }

    @Test
    void requiresAllArguments() {
        assertThatThrownBy(() -> Account.openCustomerAccount(null, NUMBER, "INR", NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Account.openCustomerAccount(OWNER, null, "INR", NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Account.openCustomerAccount(OWNER, NUMBER, null, NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Account.openCustomerAccount(OWNER, NUMBER, "INR", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void debitNormalTypesAreAssetAndExpense() {
        assertThat(AccountType.values())
                .filteredOn(AccountType::isDebitNormal)
                .containsExactlyInAnyOrder(AccountType.ASSET, AccountType.EXPENSE);
    }
}

package com.trueledger.unit.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountStatus;
import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;
import com.trueledger.common.money.InvalidAmountException;
import com.trueledger.common.money.Money;
import com.trueledger.support.TestAccounts;
import com.trueledger.transfer.domain.MoneyMovementRejectedException;
import com.trueledger.transfer.domain.MoneyMovementRules;

class MoneyMovementRulesTest {

    @Test
    void acceptsAmountsUpToAndIncludingTheLimit() {
        assertThat(MoneyMovementRules.parseAmount("0.01")).isEqualTo(Money.of(1, "INR"));
        assertThat(MoneyMovementRules.parseAmount("1000000.00")).isEqualTo(Money.of(100_000_000L, "INR"));
    }

    @Test
    void rejectsOnePaisaAboveTheLimitWith422() {
        assertCode(() -> MoneyMovementRules.parseAmount("1000000.01"), ErrorCode.AMOUNT_LIMIT_EXCEEDED);
    }

    @Test
    void badFormatsAreStill400NotTheLimitError() {
        assertThatThrownBy(() -> MoneyMovementRules.parseAmount("99999999999999999999"))
                .isInstanceOf(InvalidAmountException.class); // too large for a long: format error first
        assertThatThrownBy(() -> MoneyMovementRules.parseAmount("1.001")).isInstanceOf(InvalidAmountException.class);
    }

    @Test
    void sameAccountIsRejected() {
        UUID id = UUID.randomUUID();
        assertCode(() -> MoneyMovementRules.requireDifferentAccounts(id, id), ErrorCode.SAME_ACCOUNT_TRANSFER);
        assertThatCode(() -> MoneyMovementRules.requireDifferentAccounts(id, UUID.randomUUID())).doesNotThrowAnyException();
    }

    @Test
    void activeCustomerAccountIsUsable() {
        assertThatCode(() -> MoneyMovementRules.requireUsableCustomerAccount(TestAccounts.customer(0)))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"FROZEN", "CLOSED"})
    void frozenOrClosedAccountIsRejected(AccountStatus status) {
        Account account = TestAccounts.customer(0);
        ReflectionTestUtils.setField(account, "status", status);

        assertCode(() -> MoneyMovementRules.requireUsableCustomerAccount(account), ErrorCode.ACCOUNT_NOT_ACTIVE);
    }

    @Test
    void systemCashIsNotACustomerAccount() {
        assertCode(() -> MoneyMovementRules.requireUsableCustomerAccount(TestAccounts.systemCash(0)),
                ErrorCode.ACCOUNT_NOT_ELIGIBLE);
    }

    private static void assertCode(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run)
                .isInstanceOf(MoneyMovementRejectedException.class)
                .satisfies(e -> assertThat(((ApiException) e).errorCode()).isEqualTo(code));
    }
}

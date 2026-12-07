package com.trueledger.unit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.trueledger.account.domain.AccountNumber;

class AccountNumberTest {

    @Test
    void buildsPrefixPaddedBodyAndCheckDigit() {
        // body 0000000001: rightmost 1 doubled = 2, sum 2, check digit (10 - 2) % 10 = 8
        assertThat(AccountNumber.fromSequence(1).value()).isEqualTo("TL00000000018");
    }

    @Test
    void matchesTheTextbookLuhnExample() {
        // Classic Luhn example: payload 7992739871 has check digit 3.
        assertThat(AccountNumber.isValid("TL79927398713")).isTrue();
        assertThat(AccountNumber.isValid("TL79927398710")).isFalse();
    }

    @Test
    void acceptsTheLargestSequenceValue() {
        AccountNumber max = AccountNumber.fromSequence(9_999_999_999L);
        assertThat(max.value()).startsWith("TL9999999999").hasSize(13);
        assertThat(AccountNumber.isValid(max.value())).isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, 10_000_000_000L})
    void rejectsSequenceValuesOutsideTheTenDigitBody(long value) {
        assertThatThrownBy(() -> AccountNumber.fromSequence(value))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void detectsEverySingleDigitTypo() {
        String valid = AccountNumber.fromSequence(4_815_162_342L).value();
        for (int pos = 2; pos < valid.length(); pos++) {
            for (char d = '0'; d <= '9'; d++) {
                if (d == valid.charAt(pos)) {
                    continue;
                }
                String typo = valid.substring(0, pos) + d + valid.substring(pos + 1);
                assertThat(AccountNumber.isValid(typo)).as("typo %s", typo).isFalse();
            }
        }
    }

    @Test
    void detectsSwappedNeighbouringDigits() {
        // TL00000000018 -> swap "1" and "8" -> TL00000000081
        assertThat(AccountNumber.isValid("TL00000000081")).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"SYSTEM_CASH", "tl00000000018", "TL0000000001", "TL000000000188", "XX00000000018", "TL0000000001A"})
    void rejectsMalformedNumbers(String candidate) {
        assertThat(AccountNumber.isValid(candidate)).isFalse();
    }

    @Test
    void constructorRefusesAnInvalidValue() {
        assertThatThrownBy(() -> new AccountNumber("TL00000000011"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void isAValueObject() {
        assertThat(AccountNumber.fromSequence(42)).isEqualTo(AccountNumber.fromSequence(42));
    }
}

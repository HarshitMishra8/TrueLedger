package com.trueledger.unit.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.trueledger.common.error.ErrorCode;
import com.trueledger.common.money.InvalidAmountException;
import com.trueledger.common.money.Money;

class MoneyTest {

    private static final String INR = "INR";

    // ------------------------------------------------------------------ parsing

    @ParameterizedTest
    @CsvSource({
            "500.00, 50000",
            "500.5,  50050",
            "500,    50000",
            "0.01,   1",
            "1250.50, 125050",
            "007.10, 710",
            // largest value that fits in a long of paise
            "92233720368547758.07, 9223372036854775807"
    })
    void parsesValidAmountsExactly(String input, long expectedPaise) {
        assertThat(Money.parsePositive(input, INR)).isEqualTo(Money.of(expectedPaise, INR));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.005", "0.001", "10.999"})
    void rejectsMoreThanTwoDecimalsInsteadOfRounding(String input) {
        assertInvalid(input, "at most 2 decimal places");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "0.0", "-5", "-0.01"})
    void rejectsZeroAndNegative(String input) {
        assertInvalid(input, "greater than zero");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e3", "1E+3", " 5", "5 ", "+5", "5.", ".5", "1,000.00", "₹500", "abc", "NaN", "Infinity", "0x10", "५००", "５００"})
    // Includes Devanagari and full-width digits: BigDecimal itself would accept them.
    void rejectsAnythingThatIsNotAPlainDecimal(String input) {
        assertInvalid(input, "decimal number");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void rejectsMissingAmount(String input) {
        assertInvalid(input, "required");
    }

    @Test
    void rejectsAmountsThatOverflowALong() {
        assertInvalid("92233720368547758.08", "too large"); // Long.MAX_VALUE + 1 paisa
        assertInvalid("99999999999999999999", "too large");
        assertInvalid("1".repeat(40), "decimal number");    // length guard
    }

    // ------------------------------------------------------------------ arithmetic

    @Test
    void addsAndSubtractsExactly() {
        Money a = Money.of(10, INR); // ₹0.10
        Money b = Money.of(20, INR); // ₹0.20
        assertThat(a.plus(b)).isEqualTo(Money.of(30, INR)); // unlike 0.1 + 0.2 in double
        assertThat(a.minus(b)).isEqualTo(Money.of(-10, INR));
        assertThat(a.negate()).isEqualTo(Money.of(-10, INR));
    }

    @Test
    void overflowThrowsInsteadOfWrapping() {
        Money max = Money.of(Long.MAX_VALUE, INR);
        assertThatThrownBy(() -> max.plus(Money.of(1, INR))).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.of(Long.MIN_VALUE, INR).minus(Money.of(1, INR)))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.of(Long.MIN_VALUE, INR).negate()).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void neverMixesCurrencies() {
        Money inr = Money.of(100, INR);
        Money usd = Money.of(100, "USD");
        assertThatThrownBy(() -> inr.plus(usd)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inr.minus(usd)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inr.compareTo(usd)).isInstanceOf(IllegalArgumentException.class);
        assertThat(inr).isNotEqualTo(usd);
    }

    @ParameterizedTest
    @ValueSource(strings = {"inr", "IN", "INRR", "1NR", ""})
    void rejectsMalformedCurrencyCodes(String currency) {
        assertThatThrownBy(() -> Money.of(1, currency)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void signPredicatesAndOrdering() {
        assertThat(Money.of(1, INR).isPositive()).isTrue();
        assertThat(Money.of(-1, INR).isNegative()).isTrue();
        assertThat(Money.zero(INR).isZero()).isTrue();
        assertThat(Money.of(5, INR)).isGreaterThan(Money.of(4, INR));
    }

    // ------------------------------------------------------------------ formatting

    @ParameterizedTest
    @CsvSource({"125050, 1250.50", "5, 0.05", "0, 0.00", "-150, -1.50", "100, 1.00"})
    void formatsWithExactlyTwoDecimals(long paise, String expected) {
        assertThat(Money.of(paise, INR).toDecimalString()).isEqualTo(expected);
    }

    @Test
    void parseAndFormatRoundTrip() {
        assertThat(Money.parsePositive("1250.5", INR).toDecimalString()).isEqualTo("1250.50");
        assertThat(Money.of(125050, INR)).hasToString("INR 1250.50");
    }

    private static void assertInvalid(String input, String messagePart) {
        assertThatThrownBy(() -> Money.parsePositive(input, INR))
                .isInstanceOf(InvalidAmountException.class)
                .hasMessageContaining(messagePart)
                .satisfies(e -> assertThat(((InvalidAmountException) e).errorCode()).isEqualTo(ErrorCode.INVALID_AMOUNT));
    }
}

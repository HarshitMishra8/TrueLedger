package com.trueledger.common.money;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An amount of money: whole minor units (paise for INR) plus an ISO-4217 currency.
 * {@code ₹1,250.50} is {@code Money(125050, "INR")}.
 *
 * <p>Rules:
 * <ul>
 *   <li>Never floating point. {@code double} cannot represent 0.10 exactly.</li>
 *   <li>Arithmetic is exact: {@link Math#addExact} throws {@link ArithmeticException} on
 *       overflow instead of silently wrapping a huge balance into a negative one.</li>
 *   <li>Different currencies never mix: {@code INR + USD} throws.</li>
 *   <li>Parsing never rounds: {@code "1.005"} is rejected, not turned into 1.00 or 1.01.</li>
 * </ul>
 *
 * <p>The value may be negative (an overdraft balance); amounts that move money are
 * created with {@link #parsePositive} or checked with {@link #isPositive()}.
 *
 * <p>v1 assumes every currency has 2 decimal places (true for INR). Currencies such as
 * JPY (0) or KWD (3) would need a per-currency scale.
 */
public record Money(long minorUnits, String currency) implements Comparable<Money> {

    /** Decimal places of the minor unit. 100 paise = 1 rupee. */
    public static final int SCALE = 2;

    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final Pattern PLAIN_DECIMAL = Pattern.compile("^\\d+(\\.\\d+)?$");
    /** Generous upper bound on input length, so absurd strings are rejected before parsing. */
    private static final int MAX_INPUT_LENGTH = 32;

    public Money {
        Objects.requireNonNull(currency, "currency");
        if (!CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("Invalid currency code: " + currency);
        }
    }

    public static Money of(long minorUnits, String currency) {
        return new Money(minorUnits, currency);
    }

    public static Money zero(String currency) {
        return new Money(0, currency);
    }

    /**
     * Parses a client-supplied amount such as {@code "500.00"}, {@code "500.5"} or {@code "500"}.
     *
     * <p>Strict on purpose: no sign, no exponent ({@code "1e3"}), no spaces, no thousands
     * separators, at most 2 decimal places, greater than zero.
     *
     * @throws InvalidAmountException with a client-safe message if any rule is broken
     */
    public static Money parsePositive(String amount, String currency) {
        if (amount == null || amount.isEmpty()) {
            throw new InvalidAmountException("Amount is required");
        }
        if (amount.startsWith("-")) {
            throw new InvalidAmountException("Amount must be greater than zero");
        }
        if (amount.length() > MAX_INPUT_LENGTH || !PLAIN_DECIMAL.matcher(amount).matches()) {
            throw new InvalidAmountException("Amount must be a decimal number such as \"500.00\"");
        }
        BigDecimal decimal = new BigDecimal(amount);
        if (decimal.scale() > SCALE) {
            throw new InvalidAmountException("Amount must have at most " + SCALE + " decimal places");
        }
        long minor;
        try {
            // movePointRight is exact; longValueExact throws instead of truncating.
            minor = decimal.movePointRight(SCALE).longValueExact();
        } catch (ArithmeticException e) {
            throw new InvalidAmountException("Amount is too large");
        }
        if (minor == 0) {
            throw new InvalidAmountException("Amount must be greater than zero");
        }
        return new Money(minor, currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(minorUnits, other.minorUnits), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.subtractExact(minorUnits, other.minorUnits), currency);
    }

    public Money negate() {
        return new Money(Math.negateExact(minorUnits), currency);
    }

    public boolean isPositive() {
        return minorUnits > 0;
    }

    public boolean isNegative() {
        return minorUnits < 0;
    }

    public boolean isZero() {
        return minorUnits == 0;
    }

    /** {@code 125050} paise becomes {@code "1250.50"}; always exactly 2 decimals. */
    public String toDecimalString() {
        return BigDecimal.valueOf(minorUnits, SCALE).toPlainString();
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(minorUnits, other.minorUnits);
    }

    /** For logs and debugging, e.g. {@code "INR 1250.50"}. */
    @Override
    public String toString() {
        return currency + " " + toDecimalString();
    }

    private void requireSameCurrency(Money other) {
        Objects.requireNonNull(other, "other");
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}

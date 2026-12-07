package com.trueledger.account.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Human-facing account number: {@code "TL" + 10-digit body + 1 Luhn check digit}.
 * Example: sequence value 1 gives body {@code 0000000001} and number {@code TL00000000018}.
 *
 * <p>The body comes from the {@code account_number_seq} database sequence (unique and
 * concurrency-safe). The check digit lets us reject a mistyped number (any single wrong
 * digit, most swapped neighbouring digits) before even querying the database.
 *
 * <p>A value object: immutable, compared by value, and impossible to construct in an
 * invalid state.
 */
public record AccountNumber(String value) {

    private static final String PREFIX = "TL";
    private static final int BODY_LENGTH = 10;
    private static final long MAX_SEQUENCE = 9_999_999_999L; // must match V5 MAXVALUE
    private static final Pattern FORMAT = Pattern.compile("^TL\\d{11}$");

    public AccountNumber {
        Objects.requireNonNull(value, "value");
        if (!isValid(value)) {
            throw new IllegalArgumentException("Invalid account number: " + value);
        }
    }

    /** Builds the account number for a value drawn from {@code account_number_seq}. */
    public static AccountNumber fromSequence(long sequenceValue) {
        if (sequenceValue < 1 || sequenceValue > MAX_SEQUENCE) {
            throw new IllegalArgumentException("Sequence value out of range: " + sequenceValue);
        }
        String body = String.format("%0" + BODY_LENGTH + "d", sequenceValue);
        return new AccountNumber(PREFIX + body + luhnCheckDigit(body));
    }

    /** True if {@code candidate} has the right shape and a correct check digit. */
    public static boolean isValid(String candidate) {
        if (candidate == null || !FORMAT.matcher(candidate).matches()) {
            return false;
        }
        String body = candidate.substring(PREFIX.length(), PREFIX.length() + BODY_LENGTH);
        int checkDigit = candidate.charAt(candidate.length() - 1) - '0';
        return luhnCheckDigit(body) == checkDigit;
    }

    /**
     * Luhn (mod 10) check digit for a string of digits.
     *
     * <p>Walk the payload from right to left; double every digit in an even position
     * counting from the right starting at 1 (i.e. the rightmost, then every second one),
     * because the check digit will be appended to the right of it. A doubled value above 9
     * has 9 subtracted (same as adding its two digits). The check digit is what brings the
     * total up to a multiple of 10.
     */
    static int luhnCheckDigit(String digits) {
        int sum = 0;
        boolean doubleIt = true; // the rightmost payload digit is doubled
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return (10 - (sum % 10)) % 10;
    }

    @Override
    public String toString() {
        return value;
    }
}

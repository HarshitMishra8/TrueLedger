package com.trueledger.unit.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.trueledger.common.error.ErrorCode;
import com.trueledger.idempotency.RequestHasher;
import com.trueledger.idempotency.domain.IdempotencyKey;
import com.trueledger.idempotency.domain.IdempotencyKey.InvalidIdempotencyKeyException;

class RequestHasherTest {

    private static final String DEPOSIT = "POST /api/v1/deposits";

    // ------------------------------------------------------------------ RequestHasher

    @Test
    void isDeterministicAnd64LowercaseHex() {
        String h = RequestHasher.hash(DEPOSIT, Map.of("amount", "500.00"));
        assertThat(h).matches("^[0-9a-f]{64}$").isEqualTo(RequestHasher.hash(DEPOSIT, Map.of("amount", "500.00")));
    }

    @Test
    void fieldOrderDoesNotMatter() {
        Map<String, String> ab = new LinkedHashMap<>();
        ab.put("accountId", "A");
        ab.put("amount", "1.00");
        Map<String, String> ba = new LinkedHashMap<>();
        ba.put("amount", "1.00");
        ba.put("accountId", "A");
        assertThat(RequestHasher.hash(DEPOSIT, ab)).isEqualTo(RequestHasher.hash(DEPOSIT, ba));
    }

    @Test
    void anyDifferenceChangesTheHash() {
        String base = RequestHasher.hash(DEPOSIT, Map.of("amount", "500.00"));
        assertThat(RequestHasher.hash(DEPOSIT, Map.of("amount", "500.01"))).isNotEqualTo(base);
        assertThat(RequestHasher.hash(DEPOSIT, Map.of("amount", "500"))).isNotEqualTo(base); // exact, as sent
        assertThat(RequestHasher.hash("POST /api/v1/withdrawals", Map.of("amount", "500.00"))).isNotEqualTo(base);
    }

    @Test
    void nullIsDifferentFromTheStringNullAndFromEmpty() {
        Map<String, String> withNull = new HashMap<>();
        withNull.put("description", null);
        String nullHash = RequestHasher.hash(DEPOSIT, withNull);

        assertThat(nullHash)
                .isNotEqualTo(RequestHasher.hash(DEPOSIT, Map.of("description", "null")))
                .isNotEqualTo(RequestHasher.hash(DEPOSIT, Map.of("description", "")))
                .isNotEqualTo(RequestHasher.hash(DEPOSIT, Map.of()));
    }

    @Test
    void lengthPrefixesPreventDelimiterAmbiguity() {
        // Without length prefixes a naive "name=value|" join could make these collide.
        Map<String, String> one = Map.of("a", "x|b=");
        Map<String, String> two = new HashMap<>(Map.of("a", "x", "b", ""));
        assertThat(RequestHasher.hash(DEPOSIT, one)).isNotEqualTo(RequestHasher.hash(DEPOSIT, two));
        assertThat(RequestHasher.hash("ab", Map.of())).isNotEqualTo(RequestHasher.hash("a", Map.of("b", "")));
    }

    @Test
    void handlesNonAsciiText() {
        assertThat(RequestHasher.hash(DEPOSIT, Map.of("description", "किराया ₹")))
                .isNotEqualTo(RequestHasher.hash(DEPOSIT, Map.of("description", "किराया")));
    }

    // ------------------------------------------------------------------ IdempotencyKey

    @ParameterizedTest
    @ValueSource(strings = {"a", "0193a5b2-7c00-7000-8000-000000000001", "order:42.retry_1"})
    void acceptsReasonableKeys(String key) {
        assertThat(new IdempotencyKey(key).value()).isEqualTo(key);
    }

    @Test
    void acceptsExactly255Characters() {
        assertThat(new IdempotencyKey("k".repeat(255)).value()).hasSize(255);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"has space", "semi;colon", "quote\"", "new\nline", "ключ", "<script>"})
    void rejectsMissingOrUnsafeKeys(String key) {
        assertThatThrownBy(() -> new IdempotencyKey(key))
                .isInstanceOf(InvalidIdempotencyKeyException.class)
                .satisfies(e -> assertThat(((InvalidIdempotencyKeyException) e).errorCode())
                        .isEqualTo(ErrorCode.IDEMPOTENCY_KEY_INVALID));
    }

    @Test
    void rejects256CharactersAndNeverEchoesTheKey() {
        assertThatThrownBy(() -> new IdempotencyKey("k".repeat(256)))
                .isInstanceOf(InvalidIdempotencyKeyException.class)
                .hasMessageNotContaining("kkkk");
        assertThatThrownBy(() -> new IdempotencyKey("<script>")).hasMessageNotContaining("<script>");
    }
}

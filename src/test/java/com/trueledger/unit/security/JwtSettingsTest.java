package com.trueledger.unit.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.trueledger.security.config.JwtSettings;

class JwtSettingsTest {

    private static final String GOOD = "x".repeat(32);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "changeme", "0123456789012345678901234567890"}) // last one: 31 bytes
    void missingOrWeakSecretStopsStartup(String secret) {
        assertThatThrownBy(() -> new JwtSettings(secret, "trueledger", Duration.ofMinutes(15)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("jwt-secret");
    }

    @Test
    void thirtyTwoBytesIsEnough() {
        assertThat(new JwtSettings(GOOD, "trueledger", Duration.ofMinutes(15)).key().getEncoded()).hasSize(32);
    }

    @Test
    void ttlMustBePositive() {
        assertThatThrownBy(() -> new JwtSettings(GOOD, "trueledger", Duration.ZERO)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void toStringNeverPrintsTheSecret() {
        String secret = "super-secret-signing-key-0123456789";

        assertThat(new JwtSettings(secret, "trueledger", Duration.ofMinutes(15)).toString())
                .doesNotContain(secret).contains("***");
    }
}

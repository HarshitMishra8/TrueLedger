package com.trueledger.security.config;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * Validated JWT settings. Built once at startup; a missing or weak secret stops the app from
 * starting (fail fast) instead of running with forgeable tokens.
 *
 * @param secret HMAC key material from TRUELEDGER_JWT_SECRET (never committed, never logged)
 */
public record JwtSettings(String secret, String issuer, Duration ttl) {

    /** HS256 needs a key at least as long as its output: 256 bits = 32 bytes (RFC 7518 §3.2). */
    static final int MIN_SECRET_BYTES = 32;

    public JwtSettings {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("trueledger.security.jwt-secret is not set (env TRUELEDGER_JWT_SECRET)");
        }
        if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("trueledger.security.jwt-secret must be at least "
                    + MIN_SECRET_BYTES + " bytes; generate one with: openssl rand -base64 48");
        }
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalStateException("trueledger.security.token-ttl must be positive");
        }
    }

    public SecretKey key() {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    @Override
    public String toString() { // records print every field by default: never the secret
        return "JwtSettings[issuer=" + issuer + ", ttl=" + ttl + ", secret=***]";
    }
}

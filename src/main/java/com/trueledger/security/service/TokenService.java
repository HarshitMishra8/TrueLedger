package com.trueledger.security.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import com.trueledger.common.user.Role;
import com.trueledger.security.config.JwtSettings;

/**
 * Issues access tokens: {@code {"iss":"trueledger","sub":"<user id>","roles":["CUSTOMER"],"iat":..,"exp":..}}
 * signed with HMAC-SHA256. Anyone can READ the claims (base64, not encrypted), so a token
 * never contains secrets or personal data beyond the user id.
 */
@Service
public class TokenService {

    private final JwtEncoder encoder;
    private final JwtSettings settings;
    private final Clock clock;

    public TokenService(JwtEncoder encoder, JwtSettings settings, Clock clock) {
        this.encoder = encoder;
        this.settings = settings;
        this.clock = clock;
    }

    /** @param lifetime seconds until expiry, for the client ("expires_in") */
    public record IssuedToken(String value, Instant expiresAt, java.time.Duration lifetime) {
    }

    public IssuedToken issue(UUID userId, Role role) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(settings.ttl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(settings.issuer())
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim("roles", List.of(role.name()))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
        return new IssuedToken(encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(), expiresAt,
                settings.ttl());
    }
}

package com.trueledger.security.config;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless JWT bearer authentication + URL-level role rules.
 *
 * <ul>
 *   <li><b>Stateless</b>: no HTTP session; every request proves itself with its token.</li>
 *   <li><b>CSRF off</b>: CSRF abuses credentials the BROWSER attaches automatically (cookies).
 *       A bearer token is attached only by our client code, so a forged cross-site request
 *       arrives without it and gets 401. (If tokens ever move into cookies, CSRF must come back.)</li>
 *   <li><b>Deny by default</b>: anything not listed requires authentication.</li>
 * </ul>
 */
@Configuration
public class SecurityConfig {

    static final String ROLES_CLAIM = "roles";

    @Bean
    SecurityFilterChain api(HttpSecurity http, ProblemAuthHandlers problems, JwtAuthenticationConverter converter)
            throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        // API documentation (springdoc). Public: it describes the API, it holds no data.
                        // Disable in production with springdoc.api-docs.enabled=false if the API is private.
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**",
                                "/swagger-ui.html", "/swagger-ui/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/transactions/*/reversals").hasRole("ADMIN")
                        .requestMatchers("/api/v1/reconciliation/**").hasRole("ADMIN")
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                        // Spring Security 7 publishes RFC 9728 metadata at /.well-known/oauth-protected-resource
                        // (and links it from WWW-Authenticate). Its default claims mTLS-bound tokens, which
                        // TrueLedger does not use (verified): publish accurate metadata instead.
                        .protectedResourceMetadata(m -> m.protectedResourceMetadataCustomizer(meta -> meta
                                .resourceName("TrueLedger API")
                                .tlsClientCertificateBoundAccessTokens(false)))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(e -> e.authenticationEntryPoint(problems).accessDeniedHandler(problems));
        return http.build();
    }

    @Bean
    JwtSettings jwtSettings(@Value("${trueledger.security.jwt-secret:}") String secret,
            @Value("${trueledger.security.issuer:trueledger}") String issuer,
            @Value("${trueledger.security.token-ttl:PT15M}") Duration ttl) {
        return new JwtSettings(secret, issuer, ttl);
    }

    @Bean
    JwtEncoder jwtEncoder(JwtSettings settings) {
        return NimbusJwtEncoder.withSecretKey(settings.key()).algorithm(MacAlgorithm.HS256).build();
    }

    /**
     * Accepts ONLY HS256 tokens signed with our key (so "alg: none" or an RS256 token is rejected),
     * and then checks: not expired / not before (60 s clock skew), our issuer, a UUID subject, and
     * exactly one known role.
     */
    @Bean
    JwtDecoder jwtDecoder(JwtSettings settings) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(settings.key()).macAlgorithm(MacAlgorithm.HS256).build();
        OAuth2TokenValidator<Jwt> subjectIsUserId = new JwtClaimValidator<String>(JwtClaimNames.SUB, SecurityConfig::isUuid);
        OAuth2TokenValidator<Jwt> oneKnownRole = new JwtClaimValidator<List<String>>(ROLES_CLAIM,
                roles -> roles != null && roles.size() == 1 && List.of("CUSTOMER", "ADMIN").contains(roles.getFirst()));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(settings.issuer()), subjectIsUserId, oneKnownRole));
        return decoder;
    }

    /** "roles": ["ADMIN"] becomes the authority ROLE_ADMIN, which hasRole("ADMIN") checks. */
    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(ROLES_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    /**
     * BCrypt via DelegatingPasswordEncoder: hashes look like "{bcrypt}$2a$10$...", so the algorithm
     * can be upgraded later without breaking old hashes. A stored value with no "{id}" prefix (e.g.
     * the '!' of the locked V6 user) would make the default encoder THROW (verified), turning a
     * login into a 500; here it simply never matches.
     */
    @Bean
    PasswordEncoder passwordEncoder() {
        DelegatingPasswordEncoder encoder = (DelegatingPasswordEncoder) PasswordEncoderFactories.createDelegatingPasswordEncoder();
        encoder.setDefaultPasswordEncoderForMatches(new NeverMatches());
        return encoder;
    }

    private static boolean isUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Used only for matching hashes in an unknown format: always "wrong password". */
    private static final class NeverMatches implements PasswordEncoder {
        @Override
        public String encode(CharSequence raw) {
            throw new UnsupportedOperationException("Never used to encode");
        }

        @Override
        public boolean matches(CharSequence raw, String encoded) {
            return false;
        }
    }
}

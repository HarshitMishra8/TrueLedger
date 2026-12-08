package com.trueledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.jayway.jsonpath.JsonPath;
import com.trueledger.security.config.JwtSettings;
import com.trueledger.security.repository.UserRepository;
import com.trueledger.security.service.AdminBootstrap;
import com.trueledger.security.service.AuthService;

/** Registration, login and token validation over real HTTP, real BCrypt and real JWTs. */
@AutoConfigureMockMvc
class AuthIT extends AbstractIntegrationTest {

    private static final String PASSWORD = "correct horse battery";

    @Autowired MockMvcTester mvc; // includes the security filter chain; no default token
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtDecoder decoder;
    @Autowired JwtSettings settings;
    @Autowired AuthService auth;
    @Autowired UserRepository users;

    // ------------------------------------------------------------------ register + login

    @Test
    void registerLoginAndUseTheToken() throws Exception {
        String email = "Riya." + UUID.randomUUID() + "@Example.COM"; // stored lower-case

        MvcTestResult registered = register(email, PASSWORD);
        assertThat(registered).hasStatus(HttpStatus.CREATED);
        assertThat(registered).bodyJson().extractingPath("$.role").isEqualTo("CUSTOMER");
        assertThat(registered).bodyJson().extractingPath("$.email").isEqualTo(email.toLowerCase());
        assertThat(registered.getResponse().getContentAsString()).doesNotContain(PASSWORD, "password");
        String userId = JsonPath.read(registered.getResponse().getContentAsString(), "$.id");

        // Stored as a salted, slow BCrypt hash, never the password itself.
        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?::uuid", String.class, userId);
        assertThat(hash).startsWith("{bcrypt}$2").doesNotContain(PASSWORD);

        MvcTestResult login = login(email.toUpperCase(), PASSWORD); // email is case-insensitive
        assertThat(login).hasStatusOk();
        assertThat(login).bodyJson().extractingPath("$.tokenType").isEqualTo("Bearer");
        assertThat(login).bodyJson().extractingPath("$.expiresIn").isEqualTo(900);
        String token = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        Jwt jwt = decoder.decode(token);
        assertThat(jwt.getSubject()).isEqualTo(userId);
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("CUSTOMER");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("trueledger"); // getIssuer() assumes a URL
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));

        // The token works, and the new account belongs to this user.
        MvcTestResult opened = mvc.post().uri("/api/v1/accounts").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"INR\"}").exchange();
        assertThat(opened).hasStatus(HttpStatus.CREATED);
        String accountId = JsonPath.read(opened.getResponse().getContentAsString(), "$.id");
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM accounts WHERE id = ?::uuid", UUID.class, accountId))
                .isEqualTo(UUID.fromString(userId));
    }

    @Test
    void duplicateEmailIs409EvenWithDifferentCase() {
        String email = "dup-" + UUID.randomUUID() + "@example.com";
        register(email, PASSWORD);

        assertProblem(register(email.toUpperCase(), PASSWORD), HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED");
    }

    @Test
    void registrationRejectsWeakOrOversizedInput() {
        assertProblem(register("short-" + UUID.randomUUID() + "@example.com", "only11chars"),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(register("not-an-email", PASSWORD), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        // 20 characters but 80 bytes in UTF-8: BCrypt would reject it (>72 bytes), so we answer 400, not 500.
        assertProblem(register("emoji-" + UUID.randomUUID() + "@example.com", "🔐".repeat(20)),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
    }

    @Test
    void wrongPasswordAndUnknownEmailLookExactlyTheSame() throws Exception {
        String email = "login-" + UUID.randomUUID() + "@example.com";
        register(email, PASSWORD);

        MvcTestResult wrongPassword = login(email, "wrong password!!");
        MvcTestResult unknownEmail = login("nobody-" + UUID.randomUUID() + "@example.com", PASSWORD);

        assertProblem(wrongPassword, HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        assertProblem(unknownEmail, HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        assertThat(withoutInstance(wrongPassword)).isEqualTo(withoutInstance(unknownEmail));
    }

    @Test
    void lockedUserWithANonBcryptHashGets401Not500() {
        // V6's anonymous user has password_hash '!' (verified: the default encoder would throw).
        assertProblem(login("anonymous@trueledger.invalid", PASSWORD), HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
    }

    // ------------------------------------------------------------------ token validation

    @Test
    void missingTokenIs401WithBearerChallengeAndProblemBody() {
        MvcTestResult result = mvc.get().uri("/api/v1/accounts/{id}", UUID.randomUUID()).exchange();

        assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        // RFC 6750 challenge; Spring Security 7 also links RFC 9728 resource metadata.
        assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
    }

    @Test
    void publishedResourceMetadataIsAccurate() {
        assertThat(mvc.get().uri("/.well-known/oauth-protected-resource")).hasStatusOk().bodyJson()
                .extractingPath("$.tls_client_certificate_bound_access_tokens").isEqualTo(false);
    }

    @Test
    void forgedOrInvalidTokensAreAll401() {
        UUID user = customerId();
        Instant now = Instant.now();
        SecretKey otherKey = new SecretKeySpec("a-different-key-that-is-also-32-bytes!!".getBytes(StandardCharsets.UTF_8),
                "HmacSHA256");
        String valid = token(settings.key(), c -> c.subject(user.toString()));

        List<String> bad = List.of(
                "not-a-jwt",
                token(otherKey, c -> c.subject(user.toString())),                                  // wrong key
                token(settings.key(), c -> c.subject(user.toString())
                        .issuedAt(now.minusSeconds(3600)).expiresAt(now.minusSeconds(120))),       // expired (> 60 s skew)
                token(settings.key(), c -> c.subject(user.toString()).issuer("evil")),             // wrong issuer
                token(settings.key(), c -> c.subject("not-a-uuid")),                               // subject not a user id
                token(settings.key(), c -> c.subject(user.toString()).claim("roles", List.of("SYSTEM"))),
                token(settings.key(), c -> c.subject(user.toString()).claim("roles", List.of("CUSTOMER", "ADMIN"))),
                unsigned(user),                                                                    // alg: none
                promoteToAdmin(valid));                                                            // edited payload

        for (String token : bad) {
            assertProblem(mvc.get().uri("/api/v1/accounts/{id}", UUID.randomUUID())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange(), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        }
        // Control: the same request with the untouched token gets past authentication (404: no such account).
        assertThat(mvc.get().uri("/api/v1/accounts/{id}", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + valid)).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void customersGet403OnAdminEndpoints() {
        String customer = "Bearer " + token(settings.key(), c -> c.subject(customerId().toString()));

        assertProblem(mvc.post().uri("/api/v1/reconciliation/runs").header(HttpHeaders.AUTHORIZATION, customer).exchange(),
                HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertProblem(mvc.get().uri("/api/v1/reconciliation/reports").header(HttpHeaders.AUTHORIZATION, customer).exchange(),
                HttpStatus.FORBIDDEN, "FORBIDDEN");
        assertProblem(mvc.post().uri("/api/v1/transactions/{id}/reversals", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, customer).header("Idempotency-Key", "k").exchange(),
                HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    @Test
    void healthIsPublicButOtherActuatorEndpointsAreNot() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/info")).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    // ------------------------------------------------------------------ admin bootstrap

    @Test
    void adminBootstrapCreatesTheAdminOnceAndNeverPromotesAnExistingCustomer() throws Exception {
        String adminEmail = "admin-" + UUID.randomUUID() + "@example.com";
        ApplicationArguments noArgs = new DefaultApplicationArguments();
        AdminBootstrap bootstrap = new AdminBootstrap(auth, users, adminEmail, PASSWORD);

        bootstrap.run(noArgs);
        bootstrap.run(noArgs); // restart: no duplicate, no error

        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = ?", String.class, adminEmail)).isEqualTo("ADMIN");
        String adminToken = JsonPath.read(login(adminEmail, PASSWORD).getResponse().getContentAsString(), "$.accessToken");
        assertThat(decoder.decode(adminToken).getClaimAsStringList("roles")).containsExactly("ADMIN");

        String customerEmail = "cust-" + UUID.randomUUID() + "@example.com";
        register(customerEmail, PASSWORD);
        new AdminBootstrap(auth, users, customerEmail, PASSWORD).run(noArgs);
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = ?", String.class, customerEmail))
                .isEqualTo("CUSTOMER");
    }

    // ------------------------------------------------------------------ helpers

    private MvcTestResult register(String email, String password) {
        return mvc.post().uri("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}").exchange();
    }

    private MvcTestResult login(String email, String password) {
        return mvc.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}").exchange();
    }

    private UUID customerId() {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, role) VALUES (?, '!', 'CUSTOMER') RETURNING id",
                UUID.class, "tok-" + UUID.randomUUID() + "@test.invalid");
    }

    /** A token with valid defaults (our issuer, CUSTOMER, 5 min), customized by {@code claims}. */
    private String token(SecretKey key, Consumer<JwtClaimsSet.Builder> claims) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder().issuer("trueledger").issuedAt(now)
                .expiresAt(now.plusSeconds(300)).claim("roles", List.of("CUSTOMER"));
        claims.accept(builder);
        return NimbusJwtEncoder.withSecretKey(key).algorithm(MacAlgorithm.HS256).build()
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), builder.build()))
                .getTokenValue();
    }

    /** {"alg":"none"} and an empty signature: must never be accepted. */
    private static String unsigned(UUID user) {
        long exp = Instant.now().plusSeconds(300).getEpochSecond();
        return b64("{\"alg\":\"none\",\"typ\":\"JWT\"}") + "."
                + b64("{\"iss\":\"trueledger\",\"sub\":\"" + user + "\",\"roles\":[\"ADMIN\"],\"exp\":" + exp + "}") + ".";
    }

    /** Re-encodes the payload with roles ADMIN but keeps the original signature. */
    private static String promoteToAdmin(String token) {
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"CUSTOMER\"", "\"ADMIN\"");
        assertThat(payload).contains("ADMIN");
        return parts[0] + "." + b64(payload) + "." + parts[2];
    }

    private static String b64(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String withoutInstance(MvcTestResult result) throws Exception {
        return result.getResponse().getContentAsString().replaceAll("\"instance\":\"[^\"]*\"", "");
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
    }
}

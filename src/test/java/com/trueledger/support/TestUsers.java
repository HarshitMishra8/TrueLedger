package com.trueledger.support;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.trueledger.common.user.Actor;
import com.trueledger.common.user.Role;
import com.trueledger.security.service.TokenService;

/**
 * Users for integration tests: a real row in {@code users} (FK target for owner_user_id,
 * initiated_by, idempotency_records.user_id) and a REAL signed access token, so every HTTP
 * test also exercises the production JwtDecoder and its validators.
 */
public final class TestUsers {

    private TestUsers() {
    }

    public static Actor customer(JdbcTemplate jdbc) {
        return create(jdbc, Role.CUSTOMER);
    }

    public static Actor admin(JdbcTemplate jdbc) {
        return create(jdbc, Role.ADMIN);
    }

    /** "Authorization" header value for this actor. */
    public static String bearer(TokenService tokens, Actor actor) {
        return "Bearer " + tokens.issue(actor.userId(), actor.role()).value();
    }

    /**
     * A MockMvcTester that runs the REAL security filter chain and sends this bearer token on
     * every request (per-request headers are added on top).
     */
    public static MockMvcTester mvcAs(WebApplicationContext context, String bearer) {
        return MockMvcTester.from(context, builder -> builder
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .defaultRequest(MockMvcRequestBuilders.get("/").header(HttpHeaders.AUTHORIZATION, bearer))
                .build());
    }

    private static Actor create(JdbcTemplate jdbc, Role role) {
        // '!' is not a valid hash: these users cannot log in with a password (tests use tokens).
        UUID id = jdbc.queryForObject(
                "INSERT INTO users (email, password_hash, role) VALUES (?, '!', ?) RETURNING id",
                UUID.class, "user-" + UUID.randomUUID() + "@test.invalid", role.name());
        return new Actor(id, role);
    }
}

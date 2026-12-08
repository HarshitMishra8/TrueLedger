package com.trueledger.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.trueledger.integration.AbstractIntegrationTest;
import com.trueledger.security.domain.User;
import com.trueledger.security.service.AuthExceptions.EmailAlreadyRegistered;
import com.trueledger.security.service.AuthService;
import com.trueledger.support.ConcurrentRunner;
import com.trueledger.support.ConcurrentRunner.Outcome;

/**
 * Ten simultaneous registrations of one email: all pass the "exists?" check, then race on the
 * INSERT. Exactly one wins; every loser must get a clean 409, never a 500 from the unique index.
 */
class ConcurrentRegistrationIT extends AbstractIntegrationTest {

    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;

    @RepeatedTest(3)
    void exactlyOneOfTenSimultaneousRegistrationsWins() throws Exception {
        String email = "race-" + UUID.randomUUID() + "@example.com";
        List<Callable<User>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> auth.register(email, "correct horse battery"));
        }

        List<Outcome<User>> outcomes = ConcurrentRunner.runAtOnce(tasks);

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertThat(outcomes).filteredOn(o -> !o.succeeded())
                .as("errors: %s", outcomes.stream().filter(o -> !o.succeeded()).map(Outcome::error).toList())
                .hasSize(9)
                .allSatisfy(o -> assertThat(o.error()).isInstanceOf(EmailAlreadyRegistered.class));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Long.class, email)).isEqualTo(1);
    }
}

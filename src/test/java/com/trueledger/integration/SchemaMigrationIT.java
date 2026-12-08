package com.trueledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.trueledger.support.LedgerInvariants;

/**
 * Proves the application context starts against a fresh PostgreSQL 18:
 * all Flyway migrations apply (as the owner role), Hibernate's {@code ddl-auto: validate}
 * passes, and the seed data and role separation are in place.
 */
class SchemaMigrationIT extends AbstractIntegrationTest {

    @Autowired
    Flyway flyway;

    @Autowired
    JdbcTemplate jdbc; // connected as trueledger_app

    @Test
    void allMigrationsAreApplied() {
        MigrationInfo[] applied = flyway.info().applied();

        assertThat(applied)
                .extracting(m -> m.getVersion().getVersion())
                .containsExactly("1", "2", "3", "4", "5", "6");
        assertThat(Arrays.stream(applied).map(MigrationInfo::getState))
                .allMatch(s -> s == MigrationState.SUCCESS);
    }

    @Test
    void appConnectsAsLeastPrivilegedRole() {
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo(APP_USER);
    }

    @Test
    void systemCashAccountIsSeeded() {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT id, type, currency, owner_user_id, overdraft_allowed "
                        + "FROM accounts WHERE account_number = 'SYSTEM_CASH'");

        assertThat(row)
                .containsEntry("type", "ASSET")
                .containsEntry("currency", "INR")
                .containsEntry("owner_user_id", null)
                .containsEntry("overdraft_allowed", false);
        // Not "balance = 0": the ITs share one database, and other test classes may already
        // have deposited through SYSTEM_CASH. What must always hold is balance = sum of entries.
        LedgerInvariants.assertHold(jdbc, List.of((UUID) row.get("id")));
    }

    @Test
    void appRoleCannotReadFlywayHistory() {
        // The app has no business touching migration metadata.
        // Spring translates SQLSTATE 42501 into BadSqlGrammarException ("bad SQL grammar"),
        // which is misleading, so assert on the PostgreSQL root cause instead.
        assertThatThrownBy(() -> jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Long.class))
                .rootCause()
                .isInstanceOf(PSQLException.class)
                .hasMessageContaining("permission denied")
                .satisfies(e -> assertThat(((PSQLException) e).getSQLState()).isEqualTo("42501"));
    }

    @Test
    void appRoleCanDrawAccountNumbersButCannotResetTheSequence() {
        Long first = jdbc.queryForObject("SELECT nextval('account_number_seq')", Long.class);
        Long second = jdbc.queryForObject("SELECT nextval('account_number_seq')", Long.class);
        assertThat(second).isGreaterThan(first);

        // setval would let the app rewind the sequence and re-issue used account numbers.
        assertThatThrownBy(() -> jdbc.queryForObject("SELECT setval('account_number_seq', 1)", Long.class))
                .rootCause()
                .isInstanceOf(PSQLException.class)
                .satisfies(e -> assertThat(((PSQLException) e).getSQLState()).isEqualTo("42501"));
    }
}

package com.trueledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Proves the DATABASE enforces the ledger invariants on its own, with no Java domain code
 * involved. If the application ever has a bug, these are the guarantees that still hold.
 *
 * <p>Uses raw JDBC with explicit {@code commit()} so each test shows exactly when a rule
 * fires: immediately (CHECK constraints, privileges, row triggers) or at COMMIT (the
 * deferred double-entry trigger).
 *
 * <p>SQLSTATE codes asserted below: 23514 check_violation, 23001 restrict_violation,
 * 23505 unique_violation, 42501 insufficient_privilege.
 */
class LedgerDbInvariantsIT extends AbstractIntegrationTest {

    private static final String CHECK_VIOLATION = "23514";
    private static final String RESTRICT_VIOLATION = "23001";
    private static final String UNIQUE_VIOLATION = "23505";
    private static final String INSUFFICIENT_PRIVILEGE = "42501";

    @Autowired
    JdbcTemplate jdbc; // trueledger_app, auto-commit: used only for test setup

    record Line(UUID accountId, String direction, long amountPaise) {}

    // ------------------------------------------------------------------ double entry

    @Test
    void balancedTransactionCommits() throws SQLException {
        UUID a = newAccount(true), b = newAccount(false);

        // Transfer ₹500.00 A→B: DEBIT A 50000, CREDIT B 50000
        UUID txn = post("TRANSFER", null,
                new Line(a, "DEBIT", 50_000), new Line(b, "CREDIT", 50_000));

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE transaction_id = ?", Long.class, txn))
                .isEqualTo(2);
    }

    @Test
    void unbalancedTransactionIsRejectedAtCommitNotAtInsert() throws SQLException {
        UUID a = newAccount(true), b = newAccount(false);
        String marker = "unbalanced-" + UUID.randomUUID();

        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            UUID txn = insertTransaction(c, "TRANSFER", null, marker);

            // ₹500 debit vs ₹400 credit: ₹100 would appear from nowhere.
            // Both INSERTs succeed: the balance trigger is DEFERRED until COMMIT...
            assertThatCode(() -> {
                insertEntry(c, txn, new Line(a, "DEBIT", 50_000));
                insertEntry(c, txn, new Line(b, "CREDIT", 40_000));
            }).doesNotThrowAnyException();

            // ...and COMMIT is where the database refuses.
            assertSqlState(c::commit, CHECK_VIOLATION, "unbalanced");
        }

        // The failed commit rolled everything back: no header, no entries.
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_transactions WHERE description = ?", Long.class, marker))
                .isZero();
    }

    @Test
    void singleEntryTransactionIsRejected() throws SQLException {
        UUID a = newAccount(true);

        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            UUID txn = insertTransaction(c, "DEPOSIT", null, null);
            insertEntry(c, txn, new Line(a, "CREDIT", 10_000));

            assertSqlState(c::commit, CHECK_VIOLATION, "at least 2 are required");
        }
    }

    @Test
    void transactionWithNoEntriesIsRejected() throws SQLException {
        // No entry rows means the entries trigger never fires; the header trigger catches it.
        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            insertTransaction(c, "DEPOSIT", null, null);

            assertSqlState(c::commit, CHECK_VIOLATION, "has 0 entries");
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -50_000})
    void nonPositiveEntryAmountIsRejectedImmediately(long amount) throws SQLException {
        UUID a = newAccount(true);

        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            UUID txn = insertTransaction(c, "DEPOSIT", null, null);

            assertSqlState(() -> insertEntry(c, txn, new Line(a, "DEBIT", amount)),
                    CHECK_VIOLATION, "ck_ledger_entries_amount_positive");
        }
    }

    // ------------------------------------------------------------------ immutability

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE ledger_entries SET amount = amount + 1",
            "DELETE FROM ledger_entries",
            "UPDATE ledger_transactions SET description = 'tampered'",
            "DELETE FROM ledger_transactions",
            "UPDATE audit_logs SET action = 'tampered'",
            "DELETE FROM audit_logs",
            "TRUNCATE ledger_entries CASCADE"
    })
    void appRoleHasNoPrivilegeToRewriteHistory(String sql) throws SQLException {
        seedLedgerAndAudit();

        try (Connection c = appConnection(); Statement st = c.createStatement()) {
            // Rejected by GRANTs (V3) before any trigger runs.
            assertSqlState(() -> st.execute(sql), INSUFFICIENT_PRIVILEGE, "permission denied");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE ledger_entries SET amount = amount + 1",
            "DELETE FROM ledger_entries",
            "UPDATE ledger_transactions SET description = 'tampered'",
            "DELETE FROM ledger_transactions",
            "UPDATE audit_logs SET action = 'tampered'",
            "DELETE FROM audit_logs",
            "TRUNCATE ledger_entries CASCADE",
            "TRUNCATE audit_logs"
    })
    void evenTheOwnerRoleCannotRewriteHistory(String sql) throws SQLException {
        seedLedgerAndAudit();

        // The owner HAS the privilege, so this proves the V2 triggers are the second wall.
        try (Connection c = ownerConnection(); Statement st = c.createStatement()) {
            assertSqlState(() -> st.execute(sql), RESTRICT_VIOLATION, "rows are immutable");
        }
    }

    // ------------------------------------------------------------------ overdraft

    @Test
    void nonOverdraftAccountCannotHaveNegativeBalance() {
        UUID a = newAccount(false);

        // Spring wraps the PSQLException; the root cause carries the SQLSTATE.
        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET balance = -1 WHERE id = ?", a))
                .rootCause()
                .isInstanceOf(PSQLException.class)
                .hasMessageContaining("ck_accounts_no_overdraft")
                .satisfies(e -> assertThat(((PSQLException) e).getSQLState()).isEqualTo(CHECK_VIOLATION));

        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, a)).isZero();
    }

    @Test
    void overdraftAccountMayGoNegative() {
        UUID a = newAccount(true);

        jdbc.update("UPDATE accounts SET balance = -1 WHERE id = ?", a);

        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, a))
                .isEqualTo(-1L);
    }

    // ------------------------------------------------------------------ reversals

    @Test
    void transactionCanBeReversedAtMostOnce() throws SQLException {
        UUID a = newAccount(true), b = newAccount(false);
        UUID original = post("TRANSFER", null, new Line(a, "DEBIT", 50_000), new Line(b, "CREDIT", 50_000));

        // First reversal mirrors the original: CREDIT A, DEBIT B.
        post("REVERSAL", original, new Line(b, "DEBIT", 50_000), new Line(a, "CREDIT", 50_000));

        // A second reversal of the same transaction would return the ₹500 twice.
        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            assertSqlState(() -> insertTransaction(c, "REVERSAL", original, null),
                    UNIQUE_VIOLATION, "uq_ledger_transactions_reverses");
        }
    }

    // ------------------------------------------------------------------ helpers

    private UUID newAccount(boolean overdraftAllowed) {
        return jdbc.queryForObject(
                "INSERT INTO accounts (account_number, type, currency, overdraft_allowed) "
                        + "VALUES (?, 'LIABILITY', 'INR', ?) RETURNING id",
                UUID.class, "TEST-" + UUID.randomUUID().toString().substring(0, 18), overdraftAllowed);
    }

    /** Inserts a transaction with its entries and commits. Throws if the DB rejects it. */
    private UUID post(String type, UUID reverses, Line... lines) throws SQLException {
        try (Connection c = appConnection()) {
            c.setAutoCommit(false);
            UUID txn = insertTransaction(c, type, reverses, null);
            for (Line line : List.of(lines)) {
                insertEntry(c, txn, line);
            }
            c.commit();
            return txn;
        }
    }

    private void seedLedgerAndAudit() throws SQLException {
        post("TRANSFER", null, new Line(newAccount(true), "DEBIT", 100), new Line(newAccount(false), "CREDIT", 100));
        jdbc.update("INSERT INTO audit_logs (action) VALUES ('TEST')");
    }

    private static UUID insertTransaction(Connection c, String type, UUID reverses, String description)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO ledger_transactions (type, currency, reverses_transaction_id, description) "
                        + "VALUES (?, 'INR', ?, ?) RETURNING id")) {
            ps.setString(1, type);
            ps.setObject(2, reverses);
            ps.setString(3, description);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static void insertEntry(Connection c, UUID txn, Line line) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO ledger_entries (transaction_id, account_id, direction, amount, balance_after) "
                        + "VALUES (?, ?, ?, ?, 0)")) {
            ps.setObject(1, txn);
            ps.setObject(2, line.accountId());
            ps.setString(3, line.direction());
            ps.setLong(4, line.amountPaise());
            ps.executeUpdate();
        }
    }

    @FunctionalInterface
    interface SqlAction {
        void run() throws SQLException;
    }

    private static void assertSqlState(SqlAction action, String sqlState, String messagePart) {
        assertThatThrownBy(action::run)
                .isInstanceOf(PSQLException.class)
                .hasMessageContaining(messagePart)
                .satisfies(e -> assertThat(((PSQLException) e).getSQLState()).isEqualTo(sqlState));
    }
}

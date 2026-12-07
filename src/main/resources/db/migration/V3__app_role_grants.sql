-- =============================================================================
-- V3: least-privilege grants for the application role (trueledger_app).
--
-- The app connects as trueledger_app; Flyway connects as trueledger_owner.
-- Even if the app is buggy or compromised (e.g. SQL injection), it is physically
-- unable to rewrite ledger history or change the schema: PostgreSQL rejects the
-- statement before the immutability triggers in V2 are even reached.
--
-- Every future migration that creates a table must include its own GRANT statements.
-- There are deliberately no ALTER DEFAULT PRIVILEGES, so nothing is granted by accident.
-- =============================================================================

GRANT USAGE ON SCHEMA public TO trueledger_app;

-- Ledger history and audit trail: append and read only.
GRANT SELECT, INSERT ON ledger_transactions, ledger_entries, audit_logs TO trueledger_app;

-- Accounts: UPDATE is needed for the cached balance and status. No DELETE:
-- accounts are closed (status = 'CLOSED'), never removed, because entries reference them.
GRANT SELECT, INSERT, UPDATE ON users, accounts TO trueledger_app;

-- Idempotency records are updated with the stored response and deleted when expired.
GRANT SELECT, INSERT, UPDATE, DELETE ON idempotency_records TO trueledger_app;

-- Reports are inserted as RUNNING and updated when finished.
GRANT SELECT, INSERT, UPDATE ON reconciliation_reports TO trueledger_app;

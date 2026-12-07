-- =============================================================================
-- V1: baseline schema for TrueLedger.
-- Runs as trueledger_owner. Never edit this file once applied: add V{n+1} instead.
--
-- Conventions:
--   * Money is BIGINT minor units (paise). ₹500.00 is stored as 50000. Never float.
--   * UUID primary keys default to uuidv7() (PostgreSQL 18). v7 UUIDs are
--     time-ordered, so new rows append to the end of the B-tree index instead of
--     landing on random pages the way v4 UUIDs do.
--   * Enumerations are VARCHAR + CHECK instead of PostgreSQL ENUM types, because
--     adding a value to a CHECK is a simple migration and maps cleanly to JPA.
-- =============================================================================

-- -----------------------------------------------------------------------------
-- users
-- -----------------------------------------------------------------------------
CREATE TABLE users (
    id            UUID         PRIMARY KEY DEFAULT uuidv7(),
    email         VARCHAR(320) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(16)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    -- One login per email address.
    CONSTRAINT uq_users_email UNIQUE (email),
    -- The app lower-cases emails; this stops "A@x.com" and "a@x.com" from
    -- becoming two accounts if some code path forgets to.
    CONSTRAINT ck_users_email_lowercase CHECK (email = lower(email)),
    -- Unknown roles must never reach authorization logic.
    CONSTRAINT ck_users_role CHECK (role IN ('CUSTOMER', 'ADMIN'))
);

-- -----------------------------------------------------------------------------
-- accounts
-- balance is a CACHED value in the account's normal-side terms
-- (LIABILITY: credits increase it; ASSET: debits increase it). It is updated in
-- the same DB transaction as the ledger entries. The entries are the source of truth.
-- -----------------------------------------------------------------------------
CREATE TABLE accounts (
    id                UUID        PRIMARY KEY DEFAULT uuidv7(),
    -- NULL for system accounts such as SYSTEM_CASH, which have no human owner.
    owner_user_id     UUID        REFERENCES users (id),
    account_number    VARCHAR(34) NOT NULL,
    type              VARCHAR(16) NOT NULL,
    currency          CHAR(3)     NOT NULL,
    status            VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    overdraft_allowed BOOLEAN     NOT NULL DEFAULT FALSE,
    balance           BIGINT      NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- Account numbers are how humans refer to accounts; they must be unambiguous.
    CONSTRAINT uq_accounts_account_number UNIQUE (account_number),
    CONSTRAINT ck_accounts_type
        CHECK (type IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    -- ISO-4217 shape. v1 only uses INR (enforced in the app), but the column is
    -- ready for more currencies without a type change.
    CONSTRAINT ck_accounts_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_accounts_status CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    -- LAST LINE OF DEFENCE against overdraft: even if the app's funds check has a
    -- bug or a race, the database refuses to store a negative balance.
    CONSTRAINT ck_accounts_no_overdraft CHECK (overdraft_allowed OR balance >= 0)
);

CREATE INDEX ix_accounts_owner ON accounts (owner_user_id);

-- -----------------------------------------------------------------------------
-- ledger_transactions: one business event (deposit, transfer, ...).
-- Immutable once written (see V2 triggers).
-- -----------------------------------------------------------------------------
CREATE TABLE ledger_transactions (
    id                      UUID         PRIMARY KEY DEFAULT uuidv7(),
    type                    VARCHAR(16)  NOT NULL,
    currency                CHAR(3)      NOT NULL,
    reverses_transaction_id UUID         REFERENCES ledger_transactions (id),
    idempotency_key         VARCHAR(255),
    -- NULL only for system-initiated postings (none exist in v1).
    initiated_by            UUID         REFERENCES users (id),
    description             VARCHAR(500),
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_ledger_transactions_type
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'TRANSFER', 'REVERSAL')),
    CONSTRAINT ck_ledger_transactions_currency CHECK (currency ~ '^[A-Z]{3}$'),
    -- A transaction can be reversed AT MOST ONCE. Two concurrent reversal
    -- requests cannot both succeed: the second hits this unique index.
    CONSTRAINT uq_ledger_transactions_reverses UNIQUE (reverses_transaction_id),
    -- A REVERSAL must point at what it reverses; nothing else may.
    CONSTRAINT ck_ledger_transactions_reversal_link
        CHECK ((type = 'REVERSAL') = (reverses_transaction_id IS NOT NULL)),
    -- A transaction cannot reverse itself.
    CONSTRAINT ck_ledger_transactions_not_self_reversal
        CHECK (reverses_transaction_id IS DISTINCT FROM id)
);

-- -----------------------------------------------------------------------------
-- ledger_entries: the debit/credit lines. Source of truth for every balance.
-- Immutable once written (see V2 triggers).
-- -----------------------------------------------------------------------------
CREATE TABLE ledger_entries (
    -- BIGINT identity (not UUID): entries are append-only and ordered; a dense
    -- increasing id gives a natural per-account ordering for keyset pagination.
    id             BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_id UUID        NOT NULL REFERENCES ledger_transactions (id),
    account_id     UUID        NOT NULL REFERENCES accounts (id),
    direction      VARCHAR(6)  NOT NULL,
    amount         BIGINT      NOT NULL,
    -- Account balance immediately after this entry (normal-side terms). Lets
    -- reconciliation verify the running-balance chain, and lets statements show
    -- balances without re-summing history.
    balance_after  BIGINT      NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_ledger_entries_direction CHECK (direction IN ('DEBIT', 'CREDIT')),
    -- Direction carries the sign; amount is always positive. A zero or negative
    -- amount would let a "debit" secretly act as a credit.
    CONSTRAINT ck_ledger_entries_amount_positive CHECK (amount > 0)
);

-- Account statement / history queries: WHERE account_id = ? AND id < ? ORDER BY id DESC
CREATE INDEX ix_ledger_entries_account_id_id ON ledger_entries (account_id, id);
-- Loading all entries of a transaction, and the balance-check trigger in V2.
CREATE INDEX ix_ledger_entries_transaction_id ON ledger_entries (transaction_id);

-- -----------------------------------------------------------------------------
-- idempotency_records: makes retried money-moving POSTs safe.
-- -----------------------------------------------------------------------------
CREATE TABLE idempotency_records (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    user_id         UUID         NOT NULL REFERENCES users (id),
    idempotency_key VARCHAR(255) NOT NULL,
    -- Hex SHA-256 of the canonical request body: same key + different body = 422.
    request_hash    CHAR(64)     NOT NULL,
    endpoint        VARCHAR(255) NOT NULL,
    -- The three fields below are NULL between the INSERT (start of the request)
    -- and the end of the same DB transaction, when the response is stored.
    transaction_id  UUID         REFERENCES ledger_transactions (id),
    response_status INTEGER,
    response_body   JSONB,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ  NOT NULL,

    -- THE idempotency guarantee: a second request with the same key from the same
    -- user cannot insert a record. A concurrent duplicate blocks on this index
    -- until the first commits, then fails with a unique violation and replays.
    CONSTRAINT uq_idempotency_user_key UNIQUE (user_id, idempotency_key),
    CONSTRAINT ck_idempotency_request_hash_hex CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_idempotency_expiry CHECK (expires_at > created_at)
);

-- Cleanup job: DELETE ... WHERE expires_at < now()
CREATE INDEX ix_idempotency_expires_at ON idempotency_records (expires_at);

-- -----------------------------------------------------------------------------
-- reconciliation_reports
-- -----------------------------------------------------------------------------
CREATE TABLE reconciliation_reports (
    id                UUID        PRIMARY KEY DEFAULT uuidv7(),
    started_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at       TIMESTAMPTZ,
    status            VARCHAR(16) NOT NULL,
    checks_run        INTEGER     NOT NULL DEFAULT 0,
    discrepancy_count INTEGER     NOT NULL DEFAULT 0,
    discrepancies     JSONB       NOT NULL DEFAULT '[]'::jsonb,
    -- 'SCHEDULER' or the id of the admin who triggered the run.
    triggered_by      VARCHAR(64) NOT NULL,

    CONSTRAINT ck_recon_status CHECK (status IN ('RUNNING', 'PASSED', 'FAILED', 'ERROR')),
    CONSTRAINT ck_recon_counts CHECK (checks_run >= 0 AND discrepancy_count >= 0),
    -- A finished report must have a finish time; a running one must not.
    CONSTRAINT ck_recon_finished
        CHECK ((status = 'RUNNING') = (finished_at IS NULL))
);

CREATE INDEX ix_recon_started_at ON reconciliation_reports (started_at DESC);

-- -----------------------------------------------------------------------------
-- audit_logs: who did what, when. Insert-only (see V2 triggers).
-- -----------------------------------------------------------------------------
CREATE TABLE audit_logs (
    id             BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_user_id  UUID         REFERENCES users (id),
    action         VARCHAR(64)  NOT NULL,
    resource_type  VARCHAR(64),
    resource_id    VARCHAR(64),
    correlation_id VARCHAR(64),
    -- VARCHAR instead of INET: holds IPv4/IPv6 text and keeps the JPA mapping simple.
    ip             VARCHAR(45),
    details        JSONB,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX ix_audit_logs_resource ON audit_logs (resource_type, resource_id);
CREATE INDEX ix_audit_logs_created_at ON audit_logs (created_at);

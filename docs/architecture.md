# TrueLedger architecture

Diagrams are [Mermaid](https://mermaid.js.org/); GitHub renders them inline.

## 1. Components

A modular monolith: one deployable, packages by feature, layered inside each feature.
Arrows point from caller to callee. Controllers never touch repositories; services own the
`@Transactional` boundary; domain classes are plain Java (no Spring, fast unit tests).

```mermaid
flowchart LR
    client([HTTP client])

    subgraph app [TrueLedger, Spring Boot]
        direction LR
        sec[Security filter chain<br/>JWT HS256 verify, role rules]
        subgraph api [Controllers: HTTP + DTOs only]
            authApi[AuthController]
            accApi[AccountController]
            moneyApi[MoneyMovementController]
            txApi[TransactionController]
            reconApi[ReconciliationController]
        end
        subgraph svc [Services: @Transactional]
            idem[IdempotencyService]
            money[MoneyMovementService<br/>ReversalService]
            ledger[LedgerService]
            accSvc[AccountService]
            recon[ReconciliationService<br/>+ nightly scheduler]
            auth[AuthService / TokenService]
        end
        subgraph dom [Domain: plain Java]
            engine[LedgerEngine<br/>balanced postings]
            rules[MoneyMovementRules<br/>ReversalRules, Money]
            checks[6 reconciliation checks]
        end
    end

    db[(PostgreSQL 18<br/>constraints, triggers,<br/>least-privilege role)]

    client --> sec --> api
    moneyApi --> idem --> money
    money --> rules
    money --> ledger --> engine
    accApi --> accSvc
    txApi --> ledger
    reconApi --> recon --> checks
    authApi --> auth
    svc --> db
```

**Two database roles.** Flyway migrates as `trueledger_owner` (DDL). The app runs as `trueledger_app`,
which may only SELECT/INSERT the ledger tables, so even a bug (or SQL injection) in the app cannot
UPDATE or DELETE ledger history.

## 2. Data model

`accounts.balance` is a cached value; the ledger entries are the source of truth, and reconciliation
proves the two agree. All amounts are `BIGINT` paise (₹1 = 100).

```mermaid
erDiagram
    users ||--o{ accounts : owns
    users ||--o{ ledger_transactions : initiated
    users ||--o{ idempotency_records : sent
    ledger_transactions ||--|{ ledger_entries : "has 2 or more"
    accounts ||--o{ ledger_entries : "is posted to"
    ledger_transactions |o--o| ledger_transactions : "reversed by (at most once)"
    ledger_transactions |o--o{ idempotency_records : "response for"

    users {
        uuid id PK
        varchar email UK
        varchar password_hash "bcrypt"
        varchar role "CUSTOMER or ADMIN"
    }
    accounts {
        uuid id PK
        uuid owner_user_id FK "NULL for SYSTEM_CASH"
        varchar account_number UK
        varchar type "ASSET, LIABILITY, ..."
        char currency "INR"
        varchar status "ACTIVE, FROZEN, CLOSED"
        boolean overdraft_allowed
        bigint balance "CHECK overdraft_allowed OR balance >= 0"
    }
    ledger_transactions {
        uuid id PK
        varchar type "DEPOSIT, WITHDRAWAL, TRANSFER, REVERSAL"
        uuid reverses_transaction_id FK "UNIQUE"
        varchar idempotency_key
        uuid initiated_by FK
        varchar description
    }
    ledger_entries {
        bigint id PK
        uuid transaction_id FK
        uuid account_id FK
        varchar direction "DEBIT or CREDIT"
        bigint amount "CHECK > 0"
        bigint balance_after
    }
    idempotency_records {
        uuid id PK
        uuid user_id FK "UNIQUE with idempotency_key"
        varchar idempotency_key
        char request_hash "SHA-256"
        varchar endpoint
        uuid transaction_id FK
        int response_status
        jsonb response_body
        timestamptz expires_at "24 h"
    }
    reconciliation_reports {
        uuid id PK
        varchar status "RUNNING, PASSED, FAILED, ERROR"
        int checks_run
        int discrepancy_count
        jsonb discrepancies
    }
```

`audit_logs` (insert-only) also exists but is not written to yet (see README limitations).

**Database-level guards** (they hold even if the Java code is wrong):

| Guard | Mechanism |
|---|---|
| Each transaction balances, ≥ 2 entries | `DEFERRABLE INITIALLY DEFERRED` constraint trigger, checked at COMMIT |
| No overdraft | `CHECK (overdraft_allowed OR balance >= 0)` on `accounts` |
| Ledger history is immutable | `BEFORE UPDATE OR DELETE` triggers raise; app role has no UPDATE/DELETE grant |
| A key is processed once per user | `UNIQUE (user_id, idempotency_key)` |
| A transaction is reversed at most once | `UNIQUE (reverses_transaction_id)` |

## 3. A transfer, with idempotency

Everything inside the box is **one** database transaction: claiming the key, locking, posting and
storing the response either all commit or all roll back.

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant API as MoneyMovementController
    participant I as IdempotencyService
    participant M as MoneyMovementService
    participant L as LedgerService / LedgerEngine
    participant DB as PostgreSQL

    C->>API: POST /api/v1/transfers<br/>Idempotency-Key: k1 {from A, to B, "300.00"}
    API->>API: validate, hash canonical body (SHA-256)
    API->>I: execute(user, k1, endpoint, hash, work)
    rect rgb(235, 245, 255)
    note over I,DB: one DB transaction (READ COMMITTED)
    I->>DB: INSERT idempotency_records (user, k1, hash) + flush
    I->>M: work()
    M->>DB: SELECT ... WHERE id IN (A, B) ORDER BY id FOR NO KEY UPDATE
    M->>M: check owner of A, ACTIVE, funds ≥ ₹300 (after the lock)
    M->>L: post [DEBIT A 30000, CREDIT B 30000]
    L->>L: refuse if Σdebits ≠ Σcredits
    L->>DB: INSERT ledger_transactions + 2 ledger_entries, UPDATE 2 balances
    I->>DB: UPDATE idempotency_records SET response = 201 + body
    I->>DB: COMMIT (deferred balance trigger runs here)
    end
    API-->>C: 201 Created, Idempotent-Replayed: false
```

## 4. Two concurrent requests with the same key

The unique index is the referee. The second INSERT waits for the first transaction, then fails.

```mermaid
sequenceDiagram
    autonumber
    participant R1 as Request 1
    participant R2 as Request 2 (same key)
    participant DB as PostgreSQL

    R1->>DB: BEGIN; INSERT record (user, k1)
    R2->>DB: BEGIN; INSERT record (user, k1)
    note right of DB: R2 blocks on the unique index<br/>(R1's row is not committed yet)
    R1->>DB: lock accounts, post, store response, COMMIT
    DB-->>R2: unique violation (23505), R2 rolls back, nothing posted
    R2->>DB: new read-only transaction: SELECT record (user, k1)
    alt same request hash
        DB-->>R2: stored 201 + body
        note over R2: replay: 201, Idempotent-Replayed: true
    else different body for the same key
        note over R2: 422 IDEMPOTENCY_KEY_REUSED
    end
```

If request 1 had **failed** (e.g. insufficient funds), its INSERT rolls back too, so request 2's INSERT
succeeds and runs as a fresh attempt. See [ADR 0004](adr/0004-idempotency-in-the-same-transaction.md).

## 5. Why opposing transfers cannot deadlock

A→B and B→A at the same time. If each locked "its" source first, they would wait for each other forever.
Here both ask PostgreSQL for `{A, B} ORDER BY id`, so both try the same row first: one waits, never a cycle.

```mermaid
sequenceDiagram
    participant T1 as Transfer A→B
    participant T2 as Transfer B→A
    participant DB as PostgreSQL (rows A < B)
    T1->>DB: lock {A,B} ORDER BY id: gets A, gets B
    T2->>DB: lock {B,A} ORDER BY id: waits for A
    T1->>DB: post, COMMIT (releases A, B)
    DB-->>T2: gets A, gets B, re-reads balances
    T2->>DB: post, COMMIT
```

Proven by `ConcurrentMoneyMovementIT` (60 simultaneous opposing transfers A↔B: no deadlock errors, exact final balances, total money conserved).

## 6. Reconciliation

Runs on demand (`POST /api/v1/reconciliation/runs`, ADMIN) and nightly at 02:00 Asia/Kolkata.
All checks read one `REPEATABLE READ, READ ONLY` snapshot, so postings that commit during the run
cannot cause false alarms.

| Check | Finds |
|---|---|
| `TRANSACTION_BALANCED` | a transaction whose debits ≠ credits |
| `TRANSACTION_MIN_ENTRIES` | a transaction with fewer than 2 entries |
| `ACCOUNT_BALANCE_MATCHES_ENTRIES` | `accounts.balance` ≠ signed Σ of its entries |
| `GLOBAL_DEBITS_EQUAL_CREDITS` | whole-ledger imbalance |
| `IDEMPOTENCY_KEY_SINGLE_TRANSACTION` | one (user, key) linked to more than one transaction |
| `BALANCE_AFTER_CHAIN` | an entry whose `balance_after` ≠ previous `balance_after` ± amount |

Results go to `reconciliation_reports` (JSONB discrepancies, capped at 100 per check).

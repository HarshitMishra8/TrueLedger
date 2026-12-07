# TrueLedger — Project Instructions for Claude Code

TrueLedger is a double-entry financial ledger backend (accounts, deposits, withdrawals,
transfers, reversals, reconciliation). It is a portfolio project for backend/fintech
internship interviews, so **correctness and my understanding matter more than speed**.

**Prime directive:** money must never be created, destroyed, duplicated or lost because of
application bugs, retries or concurrent requests.

---

## How to work with me (read first, every session)

1. **One milestone at a time.** Never start the next milestone until the current one's
   acceptance criteria pass and I have approved. At the start of a session, check the
   repo state (`git log --oneline -15`, `git status`, the `docs/PROGRESS.md` file) to see where we are.
2. **Plan, then build automatically.** For each milestone, show the objective, the files to
   create or change, and the approach, then go ahead and build it on my machine (installing
   tools, creating files, running builds and tests) without waiting for a "go". Stop only at
   commit points, and for decisions that change the tech stack or design.
3. **Teach while building.** I know Java, OOP and SQL basics but am still learning advanced
   backend engineering. For every new concept, explain briefly:
   what problem it solves → why TrueLedger needs it → how it works internally →
   what breaks without it → 2–3 likely interview questions.
   Explain simply first, then the internals. Keep explanations short and concrete (use ₹ examples).
4. **Small increments.** Write code in small sections (one class or one migration at a time),
   explaining important lines and design decisions. No dumps of thousands of lines.
5. **Verify, never assume.** After each section, compile and run the relevant tests
   (`./mvnw test` or a targeted `-Dtest=...`). Never say something works without having run it.
   If a test fails, show me the failure and explain the cause before fixing it.
6. **Be honest.** Flag production-grade limitations, shortcuts and anything you are unsure of.
   Never claim production readiness or performance numbers without measurements.
7. **I make all commits myself.** Never run `git init`, `git add`, `git commit` or `git push`.
   At each logical step, stop and give me the exact commands to run, with a Conventional
   Commit message (`feat:`, `fix:`, `test:`, `docs:`, `chore:`). Never put secrets in files
   that would be committed.
8. **Update `docs/PROGRESS.md`** at the end of each milestone: what was done, decisions made,
   known limitations, and what's next.
9. At the end of each milestone, give me: commands to run and test it myself, edge cases
   considered, and the acceptance-criteria checklist with pass/fail.

---

## Tech stack (do not change without asking)

- Java 25 (LTS), Spring Boot 4.1.x (latest stable 4.x; 3.x is out of OSS support), Maven Wrapper
- Spring Web, Spring Data JPA (Hibernate), Bean Validation, Spring Boot Actuator, Micrometer
- Spring Security with OAuth2 Resource Server JWT support (Nimbus `JwtEncoder`/`JwtDecoder`,
  HMAC key from env var). **Add Spring Security only in Milestone 10.**
- PostgreSQL 18, Flyway (owns the schema; Hibernate `ddl-auto: validate`)
- JUnit 5, Mockito, AssertJ, Testcontainers (real PostgreSQL), Spring Boot integration tests
- Docker, Docker Compose, GitHub Actions; springdoc-openapi for Swagger UI
- No Redis, Kafka, Lombok or microservices unless I explicitly approve a justified reason.
- No deprecated APIs. Follow current Spring Boot 4 conventions. If unsure about an API in
  Spring Boot 4 / Hibernate 7 / Jackson 3, check the docs instead of guessing.

---

## Architecture

Modular monolith, package-by-feature, layered inside each feature:
`Controller (api) → Service (@Transactional boundary) → Domain (pure Java) → Repository → DB`

```
com.trueledger
├── common/         Money, error handling (ProblemDetail), CorrelationIdFilter, config
├── account/        api/ service/ domain/ repository/
├── ledger/         domain/ (LedgerEngine, Posting, EntryDirection) repository/
├── transfer/       api/ service/ lock/ (AccountLocker)
├── idempotency/    service/ repository/ RequestHasher
├── reconciliation/ api/ service/ checks/ (one class per check) scheduler/
├── audit/
└── security/       (Milestone 10)
tests: unit/ (Mockito, pure domain), integration/ (Testcontainers), concurrency/
```

Rules:
- Controllers handle HTTP and DTOs only. No business logic in controllers or repositories.
- `domain/` classes avoid Spring/JPA imports where practical, so they can be unit-tested fast.
- DTOs are Java `record`s. Never expose JPA entities in the API.
- `@Transactional` goes on application service methods, never on controllers.
- `spring.jpa.open-in-view: false`.

---

## Financial design (the core of the project)

### Money
- Stored as `BIGINT` **minor units** (paise) in the DB; in Java, a `Money` value object
  (long minor units + currency) using `Math.addExact`/`subtractExact` (overflow throws).
- API accepts amounts as **strings** like `"500.00"`, parsed via `BigDecimal`; reject (never round)
  more than 2 decimal places, zero, or negative values. **Never use float/double for money.**
- Single currency (INR) in v1; currency column exists; multi-currency/FX is out of scope.

### Double-entry
- Account types: ASSET (debit-normal), LIABILITY (credit-normal), EQUITY, REVENUE, EXPENSE.
- Customer accounts are **LIABILITY** (the bank owes the customer). `SYSTEM_CASH` is an ASSET
  system account created by migration (no owner).
- Each entry: `direction` (DEBIT/CREDIT) + **positive** `amount`. Every transaction has ≥ 2
  entries and Σdebits = Σcredits.
  - Deposit ₹X to A: DEBIT SYSTEM_CASH X, CREDIT A X
  - Withdraw ₹X from A: DEBIT A X, CREDIT SYSTEM_CASH X
  - Transfer ₹X A→B: DEBIT A X, CREDIT B X
  - Reversal: new REVERSAL transaction mirroring the original's entries.
- `accounts.balance` is a cached balance in the account's normal-side terms, updated in the
  same DB transaction as the entries. Each entry stores `balance_after`.

### Invariants: enforce in BOTH the application and the database
| Invariant | App layer | DB layer |
|---|---|---|
| Debits = credits per txn | `LedgerEngine` refuses unbalanced postings | DEFERRABLE INITIALLY DEFERRED constraint trigger checks sum and ≥2 entries at COMMIT |
| No overdraft | check after acquiring row lock | `CHECK (overdraft_allowed OR balance >= 0)` |
| Ledger immutability | no update/delete methods on ledger repositories | BEFORE UPDATE/DELETE triggers raise; app DB role has only SELECT/INSERT on ledger tables |
| No duplicate processing | idempotency service | `UNIQUE(user_id, idempotency_key)`; `UNIQUE(reverses_transaction_id)` |
| Balance = Σ entries | update in same txn | verified by reconciliation |

### Concurrency
- Pessimistic locking at READ COMMITTED: lock all involved accounts in **one** query:
  `SELECT ... FROM accounts WHERE id IN (...) ORDER BY id FOR UPDATE`.
  The DB orders the locks consistently, which prevents A→B / B→A deadlocks. Do NOT sort UUIDs in Java
  (`UUID.compareTo` is signed and disagrees with PostgreSQL ordering).
- Re-read balances only after acquiring locks; validate funds after locking.
- Known limitation to document: `SYSTEM_CASH` is a hot row for deposits/withdrawals.

### Idempotency
- `Idempotency-Key` header required on all money-moving POSTs.
- Inside the **same DB transaction** as the posting: INSERT idempotency record (unique key)
  → lock accounts → post → store response → COMMIT.
- Concurrent duplicate: blocks on the unique index, then gets a unique violation → handle in a
  new transaction: load the stored record and replay the original response.
- Same key + different request body (SHA-256 of canonical body) → 422 `IDEMPOTENCY_KEY_REUSED`.
- v1 semantics: failed requests roll back entirely (no record stored), so a retry is a fresh attempt.
  Document this trade-off versus Stripe-style stored failures.

### Reconciliation
Checks (one class each): every transaction balances; ≥2 entries per transaction; cached balance
= Σ entries per account; global Σdebits = Σcredits; no idempotency key mapped to >1 transaction;
`balance_after` chain consistent. Results are saved to `reconciliation_reports` (JSONB discrepancies).
Run on demand (admin) and via `@Scheduled`. Note: multi-instance needs ShedLock (out of scope).

---

## Database schema (Flyway, `src/main/resources/db/migration`)

- `users` (id UUID, email UNIQUE, password_hash, role CHECK IN ('CUSTOMER','ADMIN'), created_at)
- `accounts` (id UUID, owner_user_id FK NULL, account_number UNIQUE, type, currency CHAR(3),
  status, overdraft_allowed, balance BIGINT, created_at, updated_at, overdraft CHECK)
- `ledger_transactions` (id UUID, type DEPOSIT/WITHDRAWAL/TRANSFER/REVERSAL, currency,
  reverses_transaction_id FK UNIQUE NULL, idempotency_key, initiated_by FK, description, created_at)
- `ledger_entries` (id BIGINT identity, transaction_id FK, account_id FK, direction,
  amount BIGINT CHECK > 0, balance_after BIGINT, created_at); indexes (account_id, id), (transaction_id)
- `idempotency_records` (id, user_id FK, idempotency_key, request_hash, endpoint,
  transaction_id FK, response_status, response_body JSONB, created_at, expires_at;
  UNIQUE(user_id, idempotency_key))
- `reconciliation_reports` (id, started_at, finished_at, status, checks_run,
  discrepancy_count, discrepancies JSONB, triggered_by)
- `audit_logs` (id, actor_user_id, action, resource_type, resource_id, correlation_id, ip,
  details JSONB, created_at), insert-only
- Two DB roles: `trueledger_owner` (runs migrations), `trueledger_app` (least privilege).
- Never edit an applied migration; always add a new `V{n}__description.sql`.
- Explain why each constraint exists in a SQL comment.

---

## API (v1)

- `POST /api/v1/accounts`, `GET /api/v1/accounts/{id}`, `GET /api/v1/accounts/{id}/balance`
- `POST /api/v1/deposits`, `POST /api/v1/withdrawals`, `POST /api/v1/transfers`
- `GET /api/v1/transactions/{id}`, `GET /api/v1/accounts/{id}/transactions` (keyset pagination)
- `POST /api/v1/transactions/{id}/reversals` (ADMIN)
- `POST /api/v1/reconciliation/runs`, `GET /api/v1/reconciliation/reports` (ADMIN)
- Errors: RFC 9457 `ProblemDetail` with stable codes (`INSUFFICIENT_FUNDS`, `ACCOUNT_NOT_FOUND`,
  `IDEMPOTENCY_KEY_REUSED`, `VALIDATION_FAILED`, ...). Never leak SQL, stack traces or internals.
- Correct status codes: 201 created, 400 validation, 401/403 auth, 404, 409 conflict,
  422 business rule violation.

---

## Testing rules (testing is not optional)

- Every milestone ships with tests; no feature is "done" without them.
- Database tests use **Testcontainers PostgreSQL**, never H2.
- Required concurrency tests (ExecutorService + CountDownLatch start gate):
  - ₹1,000 balance, 2 concurrent ₹800 withdrawals → exactly one succeeds, final balance ₹200
  - 50+ concurrent opposing transfers A↔B → no deadlock errors, total money conserved
  - 20 concurrent requests with the same idempotency key → exactly one posting
- Invariant assertions after integration/concurrency tests: Σdebits = Σcredits, balances = Σ entries,
  no negative balances on non-overdraft accounts.
- Test that the DB itself rejects: unbalanced transactions, UPDATE/DELETE on ledger rows, overdraft.

---

## Milestones (track status in docs/PROGRESS.md)

1. Design ✅ (this file)
2. Project setup, PostgreSQL, Flyway baseline schema + triggers + roles, Testcontainers base test class
3. Account management
4. Double-entry ledger engine (Money, LedgerEngine, DB trigger tests)
5. Deposits, withdrawals, transfers
6. ACID + concurrency control (locking, deadlock tests)
7. Idempotency
8. Immutability + reversals
9. Reconciliation engine + scheduler
10. Authentication & authorization (JWT, roles, ownership checks)
11. Test hardening and coverage (JaCoCo)
12. Docker image, docker-compose, GitHub Actions CI
13. Docs: README, architecture/ER/sequence diagrams (Mermaid), ADRs, Postman collection, interview notes

Out of scope for v1: multi-currency/FX, fees/interest, horizontal scaling, KYC.

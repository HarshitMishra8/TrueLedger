# TrueLedger

A double-entry ledger backend: accounts, deposits, withdrawals, transfers, reversals and
reconciliation. Built with Java 25, Spring Boot 4, PostgreSQL 18, Flyway and Testcontainers.

The core rule: **money must never be created, destroyed, duplicated or lost** because of
application bugs, retries or concurrent requests. Each rule is enforced twice, once in the
application and once in the database, and tests prove both layers.

[![CI](../../actions/workflows/ci.yml/badge.svg)](../../actions/workflows/ci.yml)

---

## What it does

| Capability | How it is protected |
|---|---|
| Every transaction balances (Σ debits = Σ credits) | `LedgerEngine` refuses unbalanced postings; a deferred PostgreSQL constraint trigger re-checks at COMMIT |
| No overdraft | Funds checked after taking row locks; `CHECK (overdraft_allowed OR balance >= 0)` |
| No lost updates under concurrency | All involved accounts locked in **one** ordered query (`ORDER BY id FOR NO KEY UPDATE`): no deadlocks |
| Retries never double-post | `Idempotency-Key` record inserted in the **same DB transaction** as the posting; `UNIQUE(user_id, key)` |
| History cannot be rewritten | Ledger tables are insert-only: triggers reject UPDATE/DELETE; the app's DB role has no UPDATE/DELETE grant |
| Mistakes are corrected, not edited | Reversal = a new transaction mirroring the original; `UNIQUE(reverses_transaction_id)` |
| Drift is detected | Reconciliation runs 6 checks on a consistent snapshot (on demand + nightly) and stores a report |
| Customers see only their own money | JWT auth; someone else's account answers **404**, exactly like a missing one |

Measured on the test suite (not a benchmark): 359 tests (213 unit, 146 integration/concurrency on real
PostgreSQL), line coverage 98%, branch coverage 88%, enforced by a JaCoCo gate in CI.

## Quick start (Docker)

Requires Docker with Compose v2.

```bash
cp .env.example .env
# Edit .env: set every password, and a real JWT secret:
#   TRUELEDGER_JWT_SECRET=$(openssl rand -base64 48)
docker compose up --build
```

- API: <http://localhost:8080>, Swagger UI: <http://localhost:8080/swagger-ui.html>
- PostgreSQL: `localhost:5433` (5433 so a local PostgreSQL on 5432 is not in the way)
- An admin is created at startup from `TRUELEDGER_ADMIN_EMAIL` / `TRUELEDGER_ADMIN_PASSWORD`.

Compose refuses to start if a secret is missing. Stop with `docker compose down` (add `-v` to delete the data).

### A first session with curl

```bash
B=http://localhost:8080/api/v1
curl -s -XPOST $B/auth/register -H 'Content-Type: application/json' \
     -d '{"email":"riya@example.com","password":"correct-horse-battery"}'
TOKEN=$(curl -s -XPOST $B/auth/login -H 'Content-Type: application/json' \
     -d '{"email":"riya@example.com","password":"correct-horse-battery"}' | jq -r .accessToken)
ACC=$(curl -s -XPOST $B/accounts -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"currency":"INR"}' | jq -r .id)
curl -s -XPOST $B/deposits -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -H "Idempotency-Key: $(uuidgen)" -d "{\"accountId\":\"$ACC\",\"amount\":\"1000.00\"}"
curl -s $B/accounts/$ACC/balance -H "Authorization: Bearer $TOKEN"
```

A Postman collection covering every endpoint is in [`docs/postman/`](docs/postman/).

## Running the tests

Requires JDK 25 and a running Docker (Testcontainers starts PostgreSQL 18).

```bash
./mvnw test     # unit tests only (fast, no Docker)
./mvnw verify   # unit + integration + concurrency tests, coverage report and coverage gate
open target/site/jacoco/index.html
```

If Testcontainers cannot find Docker (e.g. with OrbStack or Colima), point it at the socket:
`DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock ./mvnw verify`.

## API (v1)

All endpoints except register/login/health/docs need `Authorization: Bearer <token>`.
Money-moving POSTs need an `Idempotency-Key` header (1–255 characters from `A-Z a-z 0-9 . _ : -`; a UUID is ideal).
Amounts are **strings** with at most 2 decimals (`"500.00"`); more decimals, zero or negative → 400.

| Method | Path | Who | Notes |
|---|---|---|---|
| POST | `/api/v1/auth/register` | public | creates a CUSTOMER |
| POST | `/api/v1/auth/login` | public | returns a 15-minute JWT |
| POST | `/api/v1/accounts` | customer | opens an INR account |
| GET | `/api/v1/accounts/{id}` | owner / admin | |
| GET | `/api/v1/accounts/{id}/balance` | owner / admin | |
| GET | `/api/v1/accounts/{id}/transactions?before=&limit=` | owner / admin | keyset pagination (`nextCursor`) |
| POST | `/api/v1/deposits` | owner / admin | idempotent |
| POST | `/api/v1/withdrawals` | owner / admin | idempotent |
| POST | `/api/v1/transfers` | owner of the source | destination may be anyone's account |
| GET | `/api/v1/transactions/{id}` | parties / admin | |
| POST | `/api/v1/transactions/{id}/reversals` | admin | idempotent |
| POST | `/api/v1/reconciliation/runs` | admin | runs all checks now |
| GET | `/api/v1/reconciliation/reports[/{id}]` | admin | |

Errors are RFC 9457 `application/problem+json` with a stable `code`, for example:

```json
{ "title": "Insufficient funds", "status": 422, "code": "INSUFFICIENT_FUNDS",
  "detail": "Account 01a2552d-... has insufficient funds for this operation",
  "instance": "/api/v1/withdrawals" }
```

Status codes: 201 created · 400 validation · 401 no/invalid token · 403 wrong role · 404 not found
(or not yours) · 409 conflict (`TRANSACTION_ALREADY_REVERSED`, `CONCURRENCY_CONFLICT`, retryable) ·
422 business rule (`INSUFFICIENT_FUNDS`, `IDEMPOTENCY_KEY_REUSED`, ...).

## Design

- [Architecture, ER and sequence diagrams](docs/architecture.md)
- [Architecture Decision Records](docs/adr/)
- [Interview notes](docs/interview-notes.md): the questions this project answers
- [Build log, decisions and limitations per milestone](docs/PROGRESS.md)

```
com.trueledger
├── common/          Money, ProblemDetail errors, Actor/roles, config
├── account/         open / view accounts
├── ledger/          LedgerEngine (double-entry posting), transactions, statements
├── transfer/        deposits, withdrawals, transfers, reversals, AccountLocker
├── idempotency/     Idempotency-Key handling, RequestHasher
├── reconciliation/  6 checks, reports, nightly scheduler
└── security/        JWT (HS256) issue/verify, users, admin bootstrap
```

A modular monolith, package-by-feature: `Controller → Service (@Transactional) → Domain (plain Java) → Repository`.
Flyway owns the schema (Hibernate only validates it).

## Known limitations (v1)

Honest list; details and alternatives in [PROGRESS.md](docs/PROGRESS.md) and the ADRs.

- **Single currency (INR).** No FX, fees or interest.
- **`SYSTEM_CASH` is a hot row:** every deposit/withdrawal locks it, so they serialize. Fine for
  this scale; a real system would shard the cash account or batch its postings.
- **Failed requests are not stored for idempotency:** a retry of a failed request is a fresh attempt
  (Stripe stores failures too). Safe, because failed requests change nothing.
- **Tokens cannot be revoked** before they expire (15 min); HS256 symmetric key; no refresh tokens,
  no login rate limiting.
- **Single instance:** the nightly reconciliation and idempotency cleanup would run on every instance
  (multi-instance needs a lock such as ShedLock).
- **Flyway runs at app startup** with the schema-owner password inside the app container. Production
  would run migrations as a separate one-off job so the app never holds DDL credentials.
- **Audit log not wired yet:** the insert-only `audit_logs` table exists, but no code writes to it, and
  there is no correlation-id filter. The ledger itself records who did what (`initiated_by`), but logins,
  failed attempts and admin reads are not audited.
- No performance numbers are claimed: nothing has been load-tested.

## Tech stack

Java 25 · Spring Boot 4.1 (Web MVC, Data JPA / Hibernate 7, Validation, Security 7 + OAuth2 Resource Server,
Actuator, Micrometer) · PostgreSQL 18 · Flyway · springdoc-openapi · JUnit 5, Mockito, AssertJ, Testcontainers ·
JaCoCo · Docker, Compose, GitHub Actions.

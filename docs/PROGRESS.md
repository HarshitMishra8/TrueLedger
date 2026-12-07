# TrueLedger — Progress

| # | Milestone | Status |
|---|---|---|
| 1 | Design | ✅ Done (see `CLAUDE.md`) |
| 2 | Project setup, PostgreSQL, Flyway baseline, Testcontainers | ✅ Done |
| 3 | Account management | ⏳ Next |
| 4 | Double-entry ledger engine | ⬜ |
| 5 | Deposits, withdrawals, transfers | ⬜ |
| 6 | ACID + concurrency control | ⬜ |
| 7 | Idempotency | ⬜ |
| 8 | Immutability + reversals | ⬜ |
| 9 | Reconciliation engine + scheduler | ⬜ |
| 10 | Authentication & authorization | ⬜ |
| 11 | Test hardening + coverage | ⬜ |
| 12 | Docker, Compose, CI | ⬜ |
| 13 | Docs, diagrams, ADRs | ⬜ |

---

## Milestone 1 — Design ✅
- Design captured in `CLAUDE.md` (money model, double-entry rules, invariants, locking,
  idempotency, reconciliation, schema, API, testing rules).
- Decision: all git commits are made by the developer by hand. Claude proposes the commands.

### Environment notes (2026-12-07)
- Java: Temurin 25.0.1 LTS ✅
- Maven: not installed globally (not needed, the project uses the Maven Wrapper `./mvnw`)
- Docker: OrbStack installed via Homebrew (engine 29.8.2). Testcontainers finds it via `/var/run/docker.sock`.
- Local psql client: 16.15 (Homebrew). The app targets PostgreSQL 18 via a container.

---

## Milestone 2: Project setup, PostgreSQL, Flyway, Testcontainers ✅

### What was done
- Spring Boot **4.1.3** / Java 25 skeleton (start.spring.io), Maven Wrapper (Maven 3.10.2).
  Surefire runs `*Test` (unit), Failsafe runs `*IT` (integration, needs Docker) on `./mvnw verify`.
- `application.yml`: app datasource as `trueledger_app`; Flyway as `trueledger_owner`;
  `ddl-auto: validate`; `open-in-view: false`. Secrets only via env vars (`.env.example`).
- `docker/postgres/init/01-roles.sh`: creates both roles; owner owns the DB/schema.
- Flyway migrations:
  - `V1__baseline_schema.sql`: 7 tables, all CHECK/UNIQUE/FK constraints commented.
  - `V2__ledger_integrity_triggers.sql`: immutability (UPDATE/DELETE/TRUNCATE) on ledger
    and audit tables; deferred constraint triggers for ≥2 entries and Σdebit = Σcredit.
  - `V3__app_role_grants.sql`: least privilege (ledger/audit: SELECT, INSERT only).
  - `V4__seed_system_accounts.sql`: `SYSTEM_CASH` (ASSET, INR, no overdraft).
- Tests (28, all passing): `SchemaMigrationIT` (4), `LedgerDbInvariantsIT` (24).
- Manual smoke test: packaged jar started against a standalone postgres:18 container,
  migrations applied, `/actuator/health` = UP.

### Decisions
- **UUIDv7** (`uuidv7()`, new in PostgreSQL 18) for UUID PKs: time-ordered, index-friendly.
- **VARCHAR + CHECK** instead of PostgreSQL ENUM types: easier to evolve, simple JPA mapping.
- **Roles created outside Flyway** (cluster-level objects; migrations run without superuser).
- **No `ALTER DEFAULT PRIVILEGES`**: each new table must GRANT explicitly.
- **Balance trigger on both tables**: a header with zero entries never fires the entries trigger.
- **Two Testcontainers users** via `@DynamicPropertySource` (`@ServiceConnection` supports one).
- Stayed on Boot 4.1.x per CLAUDE.md, although 4.2.0 is now the latest stable.

### Known limitations
- The schema owner can still `DROP TRIGGER` / `ALTER TABLE`. Immutability protects against the
  app and against accidents, not against a malicious DBA. Production would add audited DDL,
  separate break-glass accounts, and possibly WAL archiving / external audit sinks.
- The balance trigger runs once per entry row at COMMIT (2 rows → 2 identical checks).
  Fine for 2–4 entries per transaction; cost not measured.
- No DB check that an entry's account currency equals the transaction currency (v1 = INR only).
- `idempotency_records.user_id` is NOT NULL but auth arrives in M10; M7 will need a user
  (e.g. a seeded dev user) until then.
- `initiated_by` is nullable (system postings). Revisit when auth lands.
- Missing DB password env var gives "password authentication failed", not a clear
  "variable missing" error. Add a fail-fast startup check in M12.
- `SYSTEM_CASH` is a single hot row for deposits/withdrawals.

### Next: Milestone 3, Account management

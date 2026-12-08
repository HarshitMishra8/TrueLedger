# TrueLedger — Progress

| # | Milestone | Status |
|---|---|---|
| 1 | Design | ✅ Done (see `CLAUDE.md`) |
| 2 | Project setup, PostgreSQL, Flyway baseline, Testcontainers | ✅ Done |
| 3 | Account management | ✅ Done |
| 4 | Double-entry ledger engine | ✅ Done |
| 5 | Deposits, withdrawals, transfers | ✅ Done |
| 6 | ACID + concurrency control | ✅ Done |
| 7 | Idempotency | ✅ Done |
| 8 | Immutability + reversals | ✅ Done |
| 9 | Reconciliation engine + scheduler | ✅ Done |
| 10 | Authentication & authorization | ✅ Done |
| 11 | Test hardening + coverage | ✅ Done (awaiting approval) |
| 12 | Docker, Compose, CI | ✅ Done (awaiting approval; CI not yet run on GitHub) |
| 13 | Docs, diagrams, ADRs | ✅ Done (awaiting approval) |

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

---

## Milestone 3: Account management ✅

### What was done
- Endpoints: `POST /api/v1/accounts` (201 + `Location`), `GET /api/v1/accounts/{id}`,
  `GET /api/v1/accounts/{id}/balance` (balance as a string, e.g. `"0.00"`).
- `V5__account_number_sequence.sql`: `account_number_seq` (1..9999999999, NO CYCLE),
  `GRANT USAGE` only to the app role (it cannot `setval`).
- Domain (`account/domain`): `AccountType` (knows debit/credit-normal side), `AccountStatus`,
  `AccountNumber` value object (`TL` + 10 digits + Luhn check digit), `Account` entity with an
  always-valid factory `openCustomerAccount` (LIABILITY, ACTIVE, 0, no overdraft, INR only),
  `AccountNotFoundException`, `UnsupportedCurrencyException`.
- `AccountRepository` extends the bare `Repository` (only `save`, `findById`, `nextAccountNumberSequence`).
- `AccountService` is the `@Transactional` boundary; time comes from an injected `Clock` (`ClockConfig`).
- `common/error`: `ErrorCode` (stable codes + status), `ApiException`, `GlobalExceptionHandler`
  producing RFC 9457 `ProblemDetail` with a `code` property for every error, including Spring's
  own 404/405/415. Unexpected exceptions are logged and returned as a generic `INTERNAL_ERROR`.
- Tests: 76 total, all passing (`./mvnw clean verify`).
  - Unit: `AccountNumberTest` (18, incl. every single-digit typo rejected), `AccountTest` (7).
  - Web slice: `AccountControllerTest` (17: 201/200, 400 validation/malformed/bad UUID,
    404, 405, 415, 422, 500 without leaking internals).
  - Integration: `AccountApiIT` (5: full HTTP→DB round trip, DB row contents, 422 stores nothing,
    SYSTEM_CASH readable, 30 concurrent openings → 30 distinct valid numbers); `SchemaMigrationIT`
    gained a sequence privilege test.
- Manual smoke test: packaged jar + postgres:18 on port 5433, all endpoints checked with curl.

### Decisions
- **No owner until M10**: customer accounts have `owner_user_id = NULL`; the owner will come from
  the JWT. No temporary `ownerUserId` request field (removing it later would break the API).
- **Customers can only open LIABILITY accounts**; type and overdraft are not request fields.
- **400 vs 422**: badly shaped currency (`"inr"`, missing) is 400 `VALIDATION_FAILED`;
  well-formed but unsupported (`"USD"`) is 422 `UNSUPPORTED_CURRENCY`.
- **UUIDv7 generated by Hibernate** (`@UuidGenerator(style = VERSION_7)`) so the id is known
  before INSERT; the DB default `uuidv7()` remains for hand-written SQL.
- **Timestamps truncated to microseconds** in Java, matching PostgreSQL, so POST and GET agree.
- **JPA annotations on the domain entity** (pragmatic; behaviour is still plain Java).
- Balance formatted with `BigDecimal.valueOf(paise, 2)`; `Money` replaces this in M4.

### Known limitations
- **No authentication/ownership yet**: anyone can read any account, including SYSTEM_CASH (M10).
- **Jackson coerces JSON numbers to strings** (`{"currency":123}` becomes `"123"`). Harmless here
  (still 400), but M5 must decide whether amounts sent as JSON numbers are rejected.
- Account number sequence values are taken before the currency check, so a rejected request
  (e.g. USD) leaves a gap. Gaps are by design and harmless (numbers are unique, not gapless).
- Account numbers are sequential, so they are guessable. Acceptable because API access is by
  UUID and M10 adds ownership checks; never treat an account number as a secret.
- `type` in the ProblemDetail is `about:blank`; clients should use `code`.
- Mockito prints a "self-attaching agent" warning on JDK 25; configure the agent in M11.

### Next: Milestone 4, Double-entry ledger engine (Money, LedgerEngine, DB trigger tests)


---

## Milestone 4: Double-entry ledger engine ✅

### What was done
- `common/money/Money`: long minor units + currency; `plus`/`minus`/`negate` with `Math.*Exact`
  (overflow throws); never mixes currencies; `parsePositive("500.00")` is strict (ASCII digits only,
  no sign/exponent/spaces, max 2 decimals, > 0, fits a long) and never rounds; `toDecimalString()`.
  New codes: `INVALID_AMOUNT` (400), `INSUFFICIENT_FUNDS` (422).
- `Account.debit/credit(Money, Instant)`: the normal-side rule (ASSET/EXPENSE increase on DEBIT,
  others on CREDIT) and the overdraft guard. `getBalance()` now returns `Money`.
- `ledger/domain`: `EntryDirection`, `TransactionType`, `Posting`, `AppliedPosting`,
  `LedgerInvariantViolationException`, `LedgerEngine` (validates ≥2 postings, single currency,
  each account once, Σdebit = Σcredit, accounts supplied and same currency; only then applies),
  `@Immutable` entities `LedgerTransaction` and `LedgerEntry`.
- Insert-only repositories `LedgerTransactionRepository`, `LedgerEntryRepository`.
- `LedgerService.post(PostingRequest, accounts)`: `Propagation.MANDATORY`; engine → header →
  entries (with `balance_after`); balances flushed by dirty checking; DB trigger re-checks at COMMIT.
- Test support: `TestAccounts` (in-memory fixtures), `LedgerInvariants.assertHold(jdbc, accountIds)`
  (global Σdebit = Σcredit, no negative non-overdraft balance, balance = Σ entries, balance_after chain).
- Tests: 155 total, all passing.
  - Unit: `MoneyTest` (48), `AccountBalanceTest` (10), `LedgerEngineTest` (13).
  - Integration: `LedgerServiceIT` (8): deposit/transfer persistence, balance_after chain,
    insufficient funds and engine violations leave no trace, MANDATORY propagation enforced,
    DB rejects an unbalanced transaction when the engine is bypassed (SQLSTATE 23514 at COMMIT),
    Hibernate never updates an `@Immutable` row.
  - Mutation check (manual): removing `@Immutable` makes Hibernate send an UPDATE, which the
    DB grant then rejects with "permission denied". Both layers work independently.

### Decisions
- **An account may appear only once per transaction** (unambiguous balance_after; no A→A at the
  lowest level). Fees with two lines on one account are out of scope for v1.
- **Engine violations are 500s, not 4xx**: clients never build postings, so a violation is our bug.
- **`LedgerService` does not lock**: the caller loads (M6: locks) accounts in the same transaction.
- **Plain UUID columns instead of `@ManyToOne`** on ledger entities (no lazy proxies needed).
- **Test fixtures use reflection** for ASSET/overdraft accounts instead of adding production methods
  nobody calls.

### Known limitations
- **No locking yet (M6)**: two concurrent postings on the same account can lose an update
  (both read ₹1,000, both write). The DB CHECK still prevents a negative balance, but a lost
  update could make cached balance ≠ Σ entries. Must be fixed before any money API is exposed.
- If `InsufficientFundsException` is thrown for the second posting, the first account's balance
  was already changed in memory. Safe only because the transaction rolls back; callers must never
  catch it and continue in the same transaction.
- Every currency is assumed to have 2 decimals.
- No upper limit per transaction yet (only "fits in a long"); M5 should add a business maximum.
- The DB balance trigger runs per entry row at COMMIT (unchanged from M2).

### Next: Milestone 5, Deposits, withdrawals, transfers (API + services on top of LedgerService)


---

## Milestone 5: Deposits, withdrawals, transfers ✅

### What was done
- Endpoints (201 + `Location: /api/v1/transactions/{id}`, body = `TransactionResponse`):
  `POST /api/v1/deposits`, `POST /api/v1/withdrawals`, `POST /api/v1/transfers`.
- Read endpoints: `GET /api/v1/transactions/{id}`; `GET /api/v1/accounts/{id}/transactions?limit=&before=`
  (statement, newest first, keyset pagination on `(account_id, id)`, limit 1..100, default 20,
  `nextCursor` as a string, fetch limit+1 instead of COUNT).
- `transfer/domain/MoneyMovementRules` (pure): amount parse + ₹10,00,000.00 limit, same-account
  check, ACTIVE + LIABILITY-only check. `MoneyMovementRejectedException` (422 codes).
- `transfer/service/MoneyMovementService`: one `@Transactional` method per operation; every
  account load goes through `loadAccounts` (one query), the single place M6 adds row locks.
- `ledger/service/TransactionQueryService`, `StatementLine` JPQL projection, `StatementPage`.
- `common/config/JacksonConfig`: JSON numbers/booleans are never coerced into String fields
  (`"amount": 500.5` is 400 `MALFORMED_REQUEST` naming the field).
- `GlobalExceptionHandler`: names the bad JSON field (from Jackson's structured path, never its
  message); handles `HandlerMethodValidationException` (bad `limit`/`before`) as 400 `VALIDATION_FAILED`.
- New codes: `TRANSACTION_NOT_FOUND` (404), `AMOUNT_LIMIT_EXCEEDED`, `ACCOUNT_NOT_ACTIVE`,
  `ACCOUNT_NOT_ELIGIBLE`, `SAME_ACCOUNT_TRANSFER` (422).
- Tests: 185 total, all passing. New: `MoneyMovementRulesTest` (8), `MoneyMovementControllerTest`
  (11), `MoneyMovementIT` (11, invariants asserted). Mutation check (manual): adding `@Validated`
  to `TransactionController` turns `limit=500` into a 500, confirming why it is absent.
- Manual smoke test with the packaged jar and curl: all endpoints behave as designed.

### Decisions
- **Amounts must be JSON strings**; coercion disabled globally (stricter for every String field).
- **Per-transaction limit ₹10,00,000.00** (422 above it; 400 for malformed amounts).
- **Only ACTIVE LIABILITY accounts** move money; SYSTEM_CASH is never a target (422 `ACCOUNT_NOT_ELIGIBLE`).
- **No balances in transaction responses** (a transfer must not reveal the receiver's balance);
  `balanceAfter` only appears in the account's own statement.
- **404 for an unknown account id in a POST body** (`ACCOUNT_NOT_FOUND`), consistent with GET.
- **No `@Validated` on controllers**: Spring MVC's built-in method validation gives a proper 400.

### Known limitations
- ✅ *Resolved in M6.* ~~**Lost updates under concurrency (measured, not theoretical).**~~ Smoke test: 10 rounds of two
  simultaneous ₹800 withdrawals from ₹1,000. **All 20 requests succeeded**; every account shows a
  cached balance of ₹200.00 while its entries sum to **−₹600.00**. Global Σdebit = Σcredit still held,
  and the DB overdraft CHECK did not fire because it only sees the (wrong) cached balance.
  Fix in M6 (row locks), detected from M9 (reconciliation: balance = Σ entries). Do not deploy before M6.
- No `Idempotency-Key` (M7): a client retry after a timeout posts twice.
- No authentication/ownership (M10): anyone can move money from any account and read any statement.
- Account ids in error messages are echoed back (they came from the request; not secret, but M10
  should return 404 for accounts the caller does not own instead of revealing they exist).
- Statement cursor is a raw entry id (works, but reveals ordering; could be made opaque later).
- `description` is free text stored as-is (max 500); no content filtering.

### Next: Milestone 6, ACID + concurrency control (row locks via `SELECT ... ORDER BY id FOR UPDATE`,
### the ₹1,000/2×₹800 and 50+ opposing-transfer concurrency tests)


---

## Milestone 6: ACID + concurrency control ✅

### What was done
- **Red first:** `concurrency/ConcurrentMoneyMovementIT` was written before the fix and failed 13/13:
  both ₹800 withdrawals from ₹1,000 succeeded (10/10 repeats); 50 × ₹100 from ₹1,000 all succeeded;
  60 opposing transfers hit `deadlock detected` (from Hibernate's flush order); 50 concurrent deposits
  lost 45 of 50 updates on SYSTEM_CASH.
- **Fix:** `AccountRepository.lockAllByIdIn` (`@Lock(PESSIMISTIC_WRITE)`, `WHERE id IN (...) ORDER BY id`);
  Hibernate emits `... order by a1_0.id for no key update` (verified from the SQL log).
  `transfer/lock/AccountLocker` (MANDATORY propagation, 404 for missing ids) is the only way
  `MoneyMovementService` loads accounts.
- **Stale-read trap removed:** SYSTEM_CASH is looked up by id only (`findIdByAccountNumber`); loading
  the entity unlocked first would make the later locked query return Hibernate's cached, stale copy.
  The unlocked multi-load (`findAllByIdIn`) and entity lookup by number were deleted.
- **Guard:** `LedgerService.post` refuses any account whose JPA lock mode is not `PESSIMISTIC_WRITE`.
- **Lock timeout:** `spring.datasource.hikari.connection-init-sql: SET lock_timeout = '5s'`.
  `PessimisticLockingFailureException` (lock timeout 55P03, deadlock 40P01) → 409 `CONCURRENCY_CONFLICT`,
  logged as WARN, nothing leaked.
- Tests: 201 total, all passing. New: `ConcurrentMoneyMovementIT` (13 incl. 10 repeats of the
  2×₹800 race), `LockTimeoutIT` (1), `LedgerServiceIT` +1 (unlocked accounts refused),
  `MoneyMovementControllerTest` +1 (409 mapping). Concurrency suite re-run 5 extra times: 5/5 green.
- Manual: the M5 curl race (10 rounds, 2 × ₹800 from ₹1,000) now gives `201 422` every round,
  balance ₹200.00, and 0 accounts where cached balance ≠ Σ entries (was 10 before).

### Decisions
- **Pessimistic locking at READ COMMITTED** (no `@Version`/optimistic retries): contention on one
  account is the normal case for money movement, and waiting is cheaper than failing and retrying.
- **One ordered lock query** for all involved accounts, ordered by PostgreSQL, not Java.
- **`FOR NO KEY UPDATE`** (Hibernate's choice for PESSIMISTIC_WRITE on PostgreSQL) is sufficient: it
  blocks other writers/lockers but not the `FOR KEY SHARE` locks taken by FK checks, and we never
  change an account's key.
- **409 (retryable), not 500, for lock conflicts.** No automatic server-side retry: a retry is the
  client's decision and becomes safe with the Idempotency-Key in M7.
- **5 s lock_timeout** applied per connection (all statements, not only money movement).

### Known limitations
- **SYSTEM_CASH is a hot row:** every deposit/withdrawal serializes on it. Measured only at test
  scale (50 concurrent deposits pass); throughput under real load not measured. Production options:
  several sharded cash accounts, or batched/asynchronous posting to the cash account.
- **Single-database guarantee only.** Locks live in PostgreSQL, so multiple app instances are fine,
  but this does not extend to external systems (e.g. a real payment network).
- `lock_timeout` also applies to any other statement waiting for a lock (e.g. future admin jobs);
  revisit if a long-running job needs longer waits (`SET LOCAL lock_timeout` per transaction).
- The guard checks the lock mode, not freshness: an account loaded unlocked and later locked in the
  same transaction would pass the guard with a stale balance. Prevented by construction (no unlocked
  load path for money movement exists) and covered by the SYSTEM_CASH concurrency test, not by the guard.
- Still open: no Idempotency-Key (M7), no authentication (M10).

### Next: Milestone 7, Idempotency (Idempotency-Key header, same-transaction record, replay, 422 on reuse,
### 20 concurrent same-key requests → exactly one posting)

---

## Milestone 7: Idempotency ✅

### What was done
- **`Idempotency-Key` header required** on `POST /deposits`, `/withdrawals`, `/transfers`.
  Missing/malformed (1–255 chars of `[A-Za-z0-9._:-]`) → 400 `IDEMPOTENCY_KEY_INVALID`.
- **`RequestHasher`:** SHA-256 over endpoint + request fields sorted by name, each value
  length-prefixed (`S<len>:<value>`, null = `N`) so `"ab"+"c"` and `"a"+"bc"` cannot collide.
- **`IdempotencyService.execute(request, work)`**, one DB transaction:
  INSERT record (flushed immediately, so the unique index is hit *before* any money moves)
  → lock accounts → post → store status + response JSON → COMMIT.
  - Duplicate key → unique violation on `uq_idempotency_user_key` → **new read-only transaction**
    loads the stored record → replay (same status, body, Location, `Idempotent-Replayed: true`).
  - Same key, different body or endpoint → 422 `IDEMPOTENCY_KEY_REUSED`.
  - Refuses to run inside an existing transaction (the replay needs a fresh one).
- **Concurrent duplicates:** the 2nd..Nth INSERT blocks on the unique index until the first
  transaction commits, then fails and replays: exactly one posting.
- `ledger_transactions.idempotency_key` and `initiated_by` are now filled.
- **Anonymous API user** (`V6__seed_anonymous_api_user.sql`) until M10 auth: `user_id` is NOT NULL,
  and with a NULL user the UNIQUE constraint would never fire (NULLs are distinct).
- **TTL 24 h** + `IdempotencyCleanupJob` (`@Scheduled`, `trueledger.idempotency.cleanup-interval`,
  default PT1H) deleting expired records.
- Tests: 242 total (156 unit + 86 integration), all passing. New: `RequestHasherTest` (19),
  `IdempotencyIT` (8: replay, stored key/user/TTL, 422 body reuse, 422 endpoint reuse,
  failed request leaves no record, per-user scope, expiry + cleanup, UTF-8 replay),
  `ConcurrentIdempotencyIT` (2 × 5 repeats: **20 concurrent same-key requests → 1 posting,
  1 fresh + 19 replays, one transaction id**; same key + different bodies concurrently → 201 + 422).
- `SchemaMigrationIT.systemCashAccountIsSeeded` no longer assumes balance 0 (test classes share one
  DB); asserts balance = Σ entries instead.

### Decisions
- **Failed requests store nothing** (whole transaction rolls back), so a retry with the same key is a
  fresh attempt. Simpler and never "remembers" transient errors (lock timeout, 409). Trade-off vs
  Stripe, which stores the failure and replays it: a client could get 422 INSUFFICIENT_FUNDS, deposit,
  retry the same key and succeed; Stripe would replay the 422.
- **Record in the same transaction as the posting:** no window where money moved but no record exists
  (or vice versa). No "in-progress" state visible to others, because uncommitted rows are invisible.
- **Hash over parsed field values as sent** (e.g. `"500.00"` vs `"500.0"` are different requests).
  Deliberately strict: different text is treated as a different request.
- **Response body stored as JSONB:** a replay is JSON-equal to the original, not byte-identical
  (JSONB normalises spacing and key order).
- **Replay returns the original response**, even if the account has changed since.

### Known limitations
- Keys are remembered for 24 h only; after cleanup the same key starts a new operation (documented contract).
- A concurrent duplicate waits as long as the first request holds its transaction (bounded by
  `lock_timeout` 5 s), instead of getting an immediate "in progress" 409.
- Cleanup job is not cluster-safe (multi-instance would need ShedLock; out of scope).
- All unauthenticated requests share the anonymous user, so keys are global until M10.
- Not tested by mutation in this milestone: that the concurrent test fails when idempotency is removed
  (it would see 20 postings; reasoning only).

### Next: Milestone 8, Immutability + reversals (`POST /transactions/{id}/reversals`, `UNIQUE(reverses_transaction_id)`)

---

## Milestone 8: Immutability + reversals ✅

### What was done
- **`POST /api/v1/transactions/{id}/reversals`** (Idempotency-Key required, optional body
  `{"description": "..."}`): posts a new REVERSAL transaction whose entries mirror the original
  (same accounts and amounts, opposite directions), linked by `reverses_transaction_id`.
  201 + Location of the reversal. The original rows are never changed.
- **`ReversalRules`** (pure Java): `mirror`, `requireReversibleType` (a REVERSAL cannot be reversed),
  `requireNotClosed` (CLOSED blocked, FROZEN allowed).
- **`ReversalService`** order: load original → lock all its accounts (same ordered lock query as
  transfers) → check "already reversed?" **after** the locks → post via LedgerService (funds check).
  A unique violation on `uq_ledger_transactions_reverses` (DB backstop) is also mapped to 409.
- New error codes: `TRANSACTION_ALREADY_REVERSED` (409, not retryable), `TRANSACTION_NOT_REVERSIBLE` (422).
- **Immutability, app layer:** `LedgerAppendOnlyTest` fails the build if a ledger repository gains
  delete/update/@Modifying methods or extends CrudRepository, or an entity loses `@Immutable` or gains
  setters. (DB layer, triggers + grants, was already covered by `LedgerDbInvariantsIT` since M2/M4.)
- No migration needed: V1 already had the REVERSAL type, link CHECK, no-self-reversal CHECK and
  UNIQUE(reverses_transaction_id).
- Tests: 280 total (175 unit + 105 integration), all passing. New: `ReversalRulesTest` (11),
  `LedgerAppendOnlyTest` (4), `MoneyMovementControllerTest` +4, `ReversalIT` (9),
  `ConcurrentReversalIT` (2 × 5 repeats: 10 concurrent reversals → exactly 1; reversal racing a
  withdrawal of the same ₹500 → exactly one wins, never negative).
- **Mutation checks (run, then reverted):**
  A) app "already reversed" check removed → still green (the DB UNIQUE backstop + 409 mapping holds);
  B) check AND mapping removed → red: 500 instead of 409, 5/5 concurrent runs fail. Even then no
  double refund was possible; only the error response was wrong.

### Decisions
- **Reverse, never edit/delete:** corrections are new rows, so history, `balance_after` chains and
  issued statements stay true.
- **Full reversal only** (no partial amounts) in v1.
- **No reversal of a reversal:** to redo the original, post a new transaction (readable audit trail).
- **Check after locking:** the second of two concurrent reversals waits on the row locks and then, at
  READ COMMITTED, sees the first one's committed REVERSAL.
- **A reversal may not overdraw:** reversing a ₹500 deposit that was already spent → 422
  INSUFFICIENT_FUNDS, nothing changes, still reversible later. (Banks may instead allow a negative
  balance for chargebacks; out of scope.)
- **CLOSED blocked, FROZEN allowed** (pulling back a fraudulent deposit from a frozen account).
- **No per-transaction amount limit** on reversals (the original already passed it).
- Retry with the same Idempotency-Key replays the first reversal (201); a new key on an
  already-reversed transaction is 409.

### Known limitations
- **ADMIN-only is not enforced yet** (no authentication until M10): anyone can reverse.
- The original's GET response does not show which transaction reversed it (only the reversal points
  back via `reversesTransactionId`); could add `reversedByTransactionId` later.
- No way to freeze/close an account via the API yet; CLOSED/FROZEN were tested by setting status in SQL.

### Next: Milestone 9, Reconciliation engine + scheduler (one class per check, reports in
### `reconciliation_reports`, on-demand admin endpoint + `@Scheduled` run)

---

## Milestone 9: Reconciliation engine + scheduler ✅

### What was done
- **6 checks** (`reconciliation/checks/`, one class each, one SQL statement each, via JdbcTemplate):
  | Check | Finds |
  |---|---|
  | `TRANSACTION_BALANCED` | transaction with Σdebits ≠ Σcredits |
  | `TRANSACTION_MIN_ENTRIES` | transaction with < 2 entries (LEFT JOIN: also 0 entries) |
  | `ACCOUNT_BALANCE_MATCHES_ENTRIES` | cached `accounts.balance` ≠ signed Σ entries (no entries ⇒ must be 0) |
  | `GLOBAL_DEBITS_EQUAL_CREDITS` | whole-ledger Σdebits ≠ Σcredits |
  | `IDEMPOTENCY_KEY_SINGLE_TRANSACTION` | same (user, key) on 2 transactions < 24 h apart (LAG window; reuse after expiry is legal) |
  | `BALANCE_AFTER_CHAIN` | first entry per account whose `balance_after` ≠ running Σ (DISTINCT ON) |
- Entry sign rule in SQL is generated from `AccountType.isDebitNormal()` (one source of truth with LedgerEngine).
- **`ReconciliationService.run`**: three transactions: INSERT report RUNNING (commit) → all checks in
  ONE read-only REPEATABLE READ transaction (single snapshot) → UPDATE report PASSED/FAILED/ERROR.
  Refuses to run inside a caller's transaction. Max 100 discrepancies per check + `TRUNCATED` note.
  A crashing check → ERROR (logged with stack trace; report holds only check name + exception type).
- **API** (ADMIN-only from M10): `POST /api/v1/reconciliation/runs` (201 + Location, synchronous),
  `GET /api/v1/reconciliation/reports?limit=20` (newest first, 1..100), `GET /api/v1/reconciliation/reports/{id}`
  (404 `RECONCILIATION_REPORT_NOT_FOUND`).
- **Scheduler**: `0 0 2 * * *` Asia/Kolkata (`trueledger.reconciliation.cron`, `-` disables).
- **Metric**: `trueledger.reconciliation.runs{status}` counter + ERROR log on FAILED/ERROR (alerting hook).
- Tests: 308 total (187 unit + 121 integration), all passing. New: `ReconciliationReportTest` (8),
  `ReconciliationControllerTest` (4), `ReconciliationIT` (16) on its **own database** `trueledger_recon`
  in the same container: one test per check with planted corruption (superuser,
  `session_replication_role = replica`, rolled back), clean ledger → PASSED, tampered balance → FAILED +
  metric, crashing check → ERROR without SQL leak, truncation, scheduler attribution, REPEATABLE READ +
  read-only verified from inside the run.
- **Mutation check:** wrong sign rule (all accounts credit-normal) → 10/16 ReconciliationIT tests red; reverted.
- Test-infra fix: `AbstractIntegrationTest.registerDatabase(...)`. Found by a guard assertion: a subclass
  `@DynamicPropertySource` cannot override the superclass's (Spring runs the superclass's last), so
  ReconciliationIT does not extend the base class.

### Decisions
- **SQL, not JPA, for checks**: set-based questions over the whole ledger; no entity loading.
- **REPEATABLE READ snapshot for the whole run**: checks agree with each other even while money moves;
  MVCC readers do not block writers.
- **Never auto-fix**: a discrepancy is a bug or tampering; correction is a human decision (reversal/adjustment).
- **ERROR beats FAILED**: an incomplete run is never reported as verified; findings so far are kept.
- **Report 201 even when FAILED**: the run resource was created; the ledger verdict is in the body.
- **No DB UNIQUE on ledger_transactions(initiated_by, idempotency_key)**: keys may be reused after expiry;
  the time-windowed check verifies instead.
- Dedicated test database, because `LedgerDbInvariantsIT` deliberately leaves raw-SQL rows that
  reconciliation (correctly) flags in the shared test DB.

### Known limitations
- **Full scan every run**: O(all entries). Fine at portfolio scale, not measured at volume. Production:
  incremental runs (watermark on entry id), daily balance snapshots, partitioned tables.
- **Synchronous POST**: a large ledger would hold the HTTP request; production would return 202 + poll.
- **Stuck RUNNING**: if the app dies mid-run the report stays RUNNING forever (could be marked ERROR on startup).
- **Multi-instance**: every instance runs the nightly job (harmless, read-only, wasteful); ShedLock out of scope.
- A long REPEATABLE READ snapshot delays VACUUM cleanup of old row versions while it runs.
- Not checked: reversal amounts actually mirror their original; idempotency_records ↔ transaction consistency.
- ADMIN-only not enforced until M10.

### Next: Milestone 10, Authentication & authorization (JWT via Spring Security OAuth2 Resource Server,
### CUSTOMER/ADMIN roles, ownership checks; replaces the anonymous API user)

---

## Milestone 10: Authentication & authorization ✅

### What was done
- **Dependencies:** `spring-boot-starter-security`, `spring-boot-starter-oauth2-resource-server`,
  `spring-boot-starter-security-test` (Spring Security 7.1.3, Nimbus JOSE 10.9.1).
- **Endpoints (public):** `POST /api/v1/auth/register` (201, CUSTOMER) and `POST /api/v1/auth/login`
  (`{accessToken, tokenType:"Bearer", expiresIn:900}`).
- **Tokens:** HS256 JWT `{iss:"trueledger", sub:<user id>, roles:[ROLE], iat, exp}`, 15 min, signed with
  `TRUELEDGER_JWT_SECRET` (≥ 32 bytes or startup fails). Decoder pinned to HS256 and validates
  exp/nbf (60 s skew), issuer, UUID subject, exactly one of CUSTOMER/ADMIN.
- **Passwords:** BCrypt via `DelegatingPasswordEncoder` (`{bcrypt}` prefix). 12–72 chars and ≤ 72 bytes
  UTF-8 (BCrypt limit; Spring Security 7 throws above it, verified). Unknown hash formats never match
  (the default would throw on V6's `'!'` → 500, verified).
- **Login:** same 401 `INVALID_CREDENTIALS` for unknown email and wrong password; unknown emails still
  run one BCrypt check against a dummy hash (timing).
- **Authorization:**
  - URL rules (`SecurityConfig`): reversals, `/api/v1/reconciliation/**`, `/actuator/**` (except health) → ADMIN.
  - Ownership (`Actor.canAccess`, `AccountAccess`): customers use only their own accounts; transfer
    *destination* may be any account; transactions visible if they touch an own account.
    Someone else's account/transaction → **404** (same body as missing).
  - Services receive an explicit `Actor`; `RequestMeta` requires one (`RequestMeta.system()` for
    in-process calls). ReversalService also checks privilege itself (defense in depth).
- 401/403 written by the filter chain as the same ProblemDetail (`UNAUTHORIZED`, `FORBIDDEN`) with a
  `WWW-Authenticate: Bearer ...` challenge.
- **Admin bootstrap:** `TRUELEDGER_ADMIN_EMAIL/PASSWORD` → ADMIN created at startup if missing; an
  existing customer is never promoted.
- `AnonymousCurrentUser` removed; `JwtCurrentUser` reads the token. Accounts now get `owner_user_id`.
- RFC 9728 metadata (`/.well-known/oauth-protected-resource`, new in Spring Security 7) customized:
  its default claimed mTLS-bound tokens, which is false here (found by probing it).
- Tests: 336 total (199 unit + 137 integration), all passing. New: `ActorTest` (4), `JwtSettingsTest` (8),
  `AuthIT` (11: register/login/token claims, duplicates, validation incl. 80-byte emoji password,
  identical bad-login responses, locked user 401 not 500, nine forged tokens incl. `alg:none`, wrong key,
  expired, edited payload, role SYSTEM → all 401, customer → 403 on admin endpoints, admin bootstrap),
  `AuthorizationIT` (5: two customers + admin). All HTTP integration tests now send real signed tokens
  through the real filter chain (`TestUsers.mvcAs`); slice tests import the real `SecurityConfig`.
- **Mutation check:** removed the withdrawal ownership check → AuthorizationIT red (another customer's
  withdrawal got 201); reverted.

### Decisions
- **404, not 403, for other people's resources** (no account enumeration); 403 only for role rules.
- **Stateless, CSRF off**: bearer tokens are not auto-attached by browsers. Must be revisited if tokens
  ever move to cookies.
- **Trust the role in the token** (no DB read per request): a role change applies within 15 min.
- **Admin from env vars, not a migration** (no credentials in git).
- **Customers may deposit** into their own accounts (simulated cash-in; a real bank would not allow
  self-service cash deposits).
- **Email whitespace is rejected (400), not trimmed**: Bean Validation runs before normalization.

### Known limitations
- **No refresh tokens, no revocation/logout:** a stolen token works until it expires (15 min). Options:
  short TTL + refresh tokens, or a deny-list (needs shared state).
- **Symmetric key (HS256):** every service that verifies tokens could also mint them. Fine for one
  service; with several, use RS256/ES256 (private key signs, public key verifies) and key rotation (`kid`).
- **No brute-force protection** (rate limiting / lockout) on login. Registration reveals whether an
  email is registered (409).
- Accounts opened before M10 have no owner: only ADMIN can reach them (dev data only).
- No password reset, email verification, or user management endpoints.

### Running locally now requires
`TRUELEDGER_JWT_SECRET` (≥ 32 bytes, e.g. `openssl rand -base64 48`), see `.env.example`.

### Next: Milestone 11, Test hardening + coverage (JaCoCo)

---

## Milestone 11: Test hardening + coverage ✅

### What was done
- **JaCoCo 0.8.16** in `pom.xml`: one agent for unit tests (surefire → `jacoco.exec`), one for
  integration tests (failsafe → `jacoco-it.exec`), merged into `jacoco-merged.exec`; HTML/XML/CSV report
  at `target/site/jacoco/`. Runs on `./mvnw verify`.
- **Coverage gate** (`check` execution): build fails below **95% lines / 85% branches** (bundle).
  Verified: raising the line floor to 0.99 fails with "lines covered ratio is 0.98, but expected minimum is 0.99".
- **Measured** (merged): lines **98.2%** (20 of 1138 missed), branches **88.5%** (37 of 322 missed),
  instructions 98.1%. Before the gap tests: 95.9% / 82.6%.
- **Gap tests** (written from the coverage report, each for a real behaviour, not for the number):
  - `ReversalServiceTest` (4, Mockito): customer refused before touching anything; the
    `uq_ledger_transactions_reverses` race maps to 409; any other constraint is rethrown unchanged;
    default description.
  - `IdempotencyRecordTest` (5): TTL, complete-once, hash match, cleanup job.
  - `SecurityGuardsTest` (3): no authentication → IllegalStateException; admin bootstrap no-op; weak
    admin password refused.
  - `LedgerTransactionTest` (2): 500/255 length limits.
  - `LedgerServiceIT` +1: posting to a detached account is refused.
  - `IdempotencyIT` +2: refuses to run inside a caller's transaction; a foreign-key error in the work
    is rethrown (not replayed) and stores no record.
  - `ConcurrentRegistrationIT` (×3): 10 concurrent registrations of one email → exactly one 201, nine
    `EMAIL_ALREADY_REGISTERED`, one row.
- **Mutation checks** (break the code, see red, restore): reversal app check (DB backstop still catches
  it), reconciliation sign rule, withdrawal ownership, registration race mapping (`saveAndFlush` →
  `save`: `ConcurrentRegistrationIT` red 3/3).
- **Flakiness:** full `clean verify` run twice more in a row: 356/356 green both times.

### Decisions
- Floors a few points under the measured values: a refactor should not break the build, a feature
  merged without tests should.
- Coverage measures what ran, not what was asserted; the mutation checks and the invariant assertions
  (`LedgerInvariants`) are the real quality signal.

### Known limitations
- Not covered (deliberately): `TrueLedgerApplication.main`, some defensive branches in
  `IdempotencyService` (incomplete stored record, SQLException fallback), array-index branches of the
  JSON-path builder in `GlobalExceptionHandler`.
- Mutation testing was manual; PIT could automate it (slow with Testcontainers).

### Local Docker note
Docker Desktop's socket link (`/var/run/docker.sock`) on this machine points to a Docker Desktop socket
that does not exist; OrbStack is the running engine. Tests were run with
`DOCKER_HOST=unix://$HOME/.orbstack/run/docker.sock ./mvnw verify`. Permanent options: export that
variable in `~/.zshrc`, set `docker.host` in `~/.testcontainers.properties`, or repair the symlink
(`orb` can do it). Not changed for you.

---

## Milestone 12: Docker, Compose, CI ✅

### What was done
- **`Dockerfile`** (multi-stage): `eclipse-temurin:25-jdk` builds with the Maven wrapper (dependency
  layer cached separately from source), then `java -Djarmode=tools extract --layers` splits the jar;
  runtime `eclipse-temurin:25-jre`, 4 layers (dependencies → loader → snapshots → application), non-root
  user `trueledger` (verified `uid=999`), `-XX:MaxRAMPercentage=75`. Tests are not run in the image build
  (they need Docker); CI runs them first.
- **`.dockerignore`**: no `target/`, `.git`, docs, or `.env` in the build context.
- **`docker-compose.yml`**: `postgres:18` (role init script mounted, named volume, `pg_isready` health
  check, `127.0.0.1:5433`) and `app` (starts only when the DB is healthy; health check on
  `/actuator/health`; `127.0.0.1:8080`). Secrets only from `.env`; `${VAR:?}` makes compose refuse to
  start without them (verified: lists each missing variable). `.env.example` gained `POSTGRES_PASSWORD`.
- **`.github/workflows/ci.yml`**: on push to main and PRs: JDK 25 Temurin with Maven cache →
  `./mvnw -B verify` (all tests + coverage gate, Testcontainers on the runner's Docker) → upload JaCoCo
  report (and test reports on failure) → build the Docker image (not pushed, GHA layer cache). Token
  permissions `contents: read`; superseded runs cancelled. Action versions checked against GitHub tags
  (checkout v7, setup-java v6, upload-artifact v7, setup-buildx v4, build-push v7).
- **Verified locally:** image builds (1 min 38 s cold); stack comes up healthy; Flyway applies V1–V6 as
  owner; admin bootstrapped; a full curl scenario (register, login, deposit, replayed retry, transfer,
  overdraw 422, customer reversal 403, admin reversal 201, reconciliation PASSED 6/6, no token 401);
  `down`/`up` keeps data and does not re-run init ("Schema is up to date"); the app role still has no
  UPDATE on `ledger_entries`.

### Bugs found while verifying
- The first app health check used `CMD-SHELL` → `/bin/sh` is dash in the image, which has no `/dev/tcp`:
  the container stayed "starting" forever although the app was up. Fixed by running `bash -c` explicitly.

### Decisions
- No curl/wget added to the runtime image (smaller attack surface); the health probe uses bash `/dev/tcp`.
- Ports bound to 127.0.0.1 so the dev database is not exposed to the local network.

### Known limitations
- **CI has not run yet**: it runs on the first push to GitHub. Not verifiable from this machine.
- **Flyway at app startup** means the app container gets the schema-owner password. Production: run
  migrations as a one-off job/init container, give the app only `trueledger_app`.
- Image is **615 MB** (as reported by `docker image ls`; most of it is the Ubuntu-based JRE). Could shrink with a
  `jlink` custom runtime or a distroless/Alpine base; not measured or attempted.
- No image publishing (registry), no image scanning (e.g. Trivy), no SBOM, base images not pinned by digest.
- The DB init script runs only on an empty volume: changing role passwords later needs `ALTER ROLE` or
  `docker compose down -v` (deletes data).

---

## Milestone 13: Docs, diagrams, ADRs ✅

### What was done
- **`README.md`**: what it guarantees and how, quick start (compose), curl session, test commands,
  API table, error format (real response body), links, known limitations, stack.
- **`docs/architecture.md`** (Mermaid): component diagram, ER diagram with DB guards, sequence diagrams
  (transfer + idempotency in one transaction; concurrent duplicate key; why opposing transfers cannot
  deadlock), reconciliation checks. Names and facts checked against the code (two errors fixed: a
  test-class name and the report statuses).
- **`docs/adr/`**: index + 8 ADRs (paise, double-entry with DB invariants, ordered pessimistic locking,
  idempotency in the same transaction, reversals, reconciliation snapshot, JWT HS256 + 404, modular monolith).
- **`docs/postman/TrueLedger.postman_collection.json`**: 28 requests in 6 folders, run top to bottom as a
  scenario, each with test scripts. Verified by replaying every request against the compose stack:
  28/28 expected statuses and error codes. (Running it with newman was blocked in this session; the
  JavaScript test scripts themselves have not been executed.)
- **`docs/interview-notes.md`**: pitch + Q&A by topic.
- **springdoc-openapi 3.2.1** (in the approved stack): `/v3/api-docs`, `/swagger-ui.html`, JWT
  "Authorize" button (`OpenApiConfig`); docs paths public in `SecurityConfig`. `OpenApiIT` (3 tests):
  spec and UI are public, list the endpoints and the bearer scheme; the API itself still needs a token.

### Gaps found while documenting (not fixed, listed honestly)
- `audit_logs` table exists but nothing writes to it; no correlation-id filter. Both appear in the
  CLAUDE.md architecture but were never part of a milestone's acceptance criteria.
- Mermaid diagrams were reviewed by hand, not rendered by a tool in this session; check them on GitHub.

### Next
v1 is complete. Candidate v2 work: audit log + correlation ids, refresh tokens / RS256, rate limiting,
ShedLock, migrations as a separate job, load test (k6/Gatling) before any performance claims.

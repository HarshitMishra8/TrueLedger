# TrueLedger interview notes

Questions an interviewer is likely to ask about this project, with short answers grounded in the code.
Each answer: the idea in one line, then how TrueLedger does it, then the trade-off.

---

## 1. The 60-second pitch

TrueLedger is a double-entry ledger backend in Java 25 / Spring Boot 4 / PostgreSQL 18. Its one
rule is that money is never created, destroyed, duplicated or lost, even with retries, concurrent
requests or bugs. Every rule is enforced twice: in the Java code and as a database constraint or
trigger, and tests prove the database alone rejects bad data. Concurrency is handled with
ordered pessimistic locks, retries with idempotency keys stored in the same transaction as the
posting, mistakes with reversals instead of edits, and a reconciliation job proves the books still
balance. 359 tests run against a real PostgreSQL in Docker, including concurrency tests.

---

## 2. Money and double-entry

**Why not `double` for money?**
Binary floating point cannot represent 0.10 exactly; errors accumulate. TrueLedger stores `long` paise
(₹500.00 = 50000), uses `Math.addExact` so overflow throws, and takes amounts as strings in JSON
(`"500.00"`), rejecting more than 2 decimals instead of rounding. ([ADR 0001](adr/0001-money-as-integer-minor-units.md))

**What is double-entry, and why use it?**
Every movement has equal debits and credits across ≥ 2 accounts, so money always comes from somewhere.
Deposit ₹1,000 to Riya: DEBIT `SYSTEM_CASH` (asset: the bank got cash) and CREDIT Riya's account
(liability: the bank now owes her). If the totals ever differ, something is broken, and that is detectable.

**Why are customer accounts liabilities?**
From the bank's point of view, a customer's balance is money the bank owes. A credit increases a
liability, which is why a deposit is a CREDIT to the customer account.

**Why keep a cached balance if entries are the truth?**
Summing every entry on each read is O(history). The cache is updated in the same transaction as the
entries, each entry stores `balance_after`, and reconciliation proves cache = Σ entries.

---

## 3. Concurrency

**Two ₹800 withdrawals hit a ₹1,000 account at the same moment. What happens?**
Each request locks the account row (`SELECT ... FOR NO KEY UPDATE`) before reading the balance. The
second waits until the first commits, then reads ₹200 and gets 422 `INSUFFICIENT_FUNDS`. Tested 10
times in a row with a start gate (`CountDownLatch`) so both really start together.

**How do you avoid deadlocks on A→B and B→A?**
Both lock `{A, B}` in one query with `ORDER BY id`, so both lock the same row first; one waits, never a
cycle. The order comes from PostgreSQL, not Java: `UUID.compareTo` compares signed longs and can
disagree with PostgreSQL's UUID order. Tested with 60 simultaneous opposing transfers. ([ADR 0003](adr/0003-pessimistic-ordered-locking.md))

**Why pessimistic, not optimistic locking?**
Money accounts are contended (and `SYSTEM_CASH` is in every deposit). Optimistic locking would fail and
retry constantly under contention. Pessimistic waits are short because transactions are short.

**What if a lock is held too long?**
`lock_timeout = 5s` is set on every connection: the waiter fails with 409 `CONCURRENCY_CONFLICT`
(retryable) instead of hanging and holding a pool connection.

**Why READ COMMITTED and not SERIALIZABLE?**
Explicit row locks give the needed guarantee for these operations; SERIALIZABLE would add retryable
serialization failures everywhere. Reconciliation, which only reads, uses REPEATABLE READ for a
consistent snapshot.

**What is the bottleneck?**
`SYSTEM_CASH`: every deposit and withdrawal locks it, so they serialize. Fix at scale: split it into N
sub-accounts, or post cash-side entries asynchronously in batches. Not measured; no load test was run.

---

## 4. Idempotency

**What problem does `Idempotency-Key` solve?**
The response to "transfer ₹300" is lost; the client retries. Without a key, ₹600 moves. With it, the
retry gets the original response (`Idempotent-Replayed: true`) and nothing moves.

**Why store the key in the same transaction as the posting?**
If the key were saved separately, a crash between "posted" and "key saved" would let the retry post again.
In one transaction, both happen or neither does. ([ADR 0004](adr/0004-idempotency-in-the-same-transaction.md))

**Twenty identical requests arrive at once. Walk me through it.**
All 20 INSERT `(user, key)`. One wins; 19 block on the unique index. When the winner commits, the 19 get
a unique violation, roll back (nothing posted), and each opens a new read-only transaction to load and
replay the stored response. The test asserts 1 fresh + 19 replays, 1 ledger transaction, exact balance.

**Why a new transaction for the replay?**
PostgreSQL marks the whole transaction as failed after an error; you cannot keep using it.

**Same key, different body?**
422 `IDEMPOTENCY_KEY_REUSED`. The SHA-256 of the canonical request + endpoint is stored and compared.

**What about a request that failed?**
It rolls back completely, so no record exists, and a retry is a fresh attempt. Safe (the failure moved no
money) but different from Stripe, which also replays stored failures.

**Why per user?**
Two customers who both happen to use the key "1" must not see each other's responses.

---

## 5. Immutability and reversals

**How do you correct a wrong transfer?**
Never by editing. An admin posts a REVERSAL transaction that mirrors the original entries. History
shows both. ([ADR 0005](adr/0005-reversals-instead-of-updates.md))

**How is the ledger protected from edits?**
Three layers: no update/delete methods (and `@Immutable` entities) in Java; `BEFORE UPDATE/DELETE`
triggers that raise; and the application's DB role has no UPDATE/DELETE privilege at all.

**How do you stop a double reversal?**
After locking the accounts, check whether a reversal exists; `UNIQUE (reverses_transaction_id)` is the
backstop if two admins race. Both paths return 409 `TRANSACTION_ALREADY_REVERSED`, and both are tested
(including by deliberately disabling the app check and watching the database catch it).

---

## 6. Reconciliation

**How would you know if balances were wrong?**
Six SQL checks (balanced transactions, ≥ 2 entries, cache = Σ entries, global debits = credits, one
transaction per key, `balance_after` chain) run on demand and nightly. Results are stored with JSONB
discrepancies. ([ADR 0006](adr/0006-reconciliation-on-a-snapshot.md))

**Why a REPEATABLE READ snapshot?**
Otherwise a balance read before a commit and entries read after it look like a mismatch: a false alarm.

**How did you test it?**
Corrupt the data directly as the schema owner (bypassing the app), run reconciliation, assert each check
finds exactly its problem, in a separate database so other tests are not affected.

---

## 7. Security

**How does auth work?**
Login returns a 15-minute HS256 JWT signed with a secret from an env var (≥ 32 bytes or startup fails).
Spring Security's resource server verifies it: algorithm pinned, issuer, UUID subject, exactly one role.
([ADR 0007](adr/0007-jwt-hs256-and-404-for-foreign-resources.md))

**Why 404 instead of 403 for another customer's account?**
403 confirms that the id exists. 404 with an identical body makes foreign and missing accounts
indistinguishable.

**Can a customer move money out of someone else's account?**
No: ownership is checked in the service after locking, using an explicit `Actor`. Paying *into* someone
else's account (transfer destination) is allowed. Tested over real HTTP with two customers.

**Weaknesses?**
No token revocation or refresh tokens; symmetric key (use RS256 with several services); no login rate
limiting; registration reveals whether an email exists (409).

**How are passwords stored?**
BCrypt. Max 72 bytes (BCrypt ignores the rest; Spring Security 7 throws, so the API returns 400). Unknown
emails still run one BCrypt check, so response time does not reveal which emails exist.

---

## 8. Testing

**How do you test concurrency?**
`ExecutorService` + `CountDownLatch` start gate so all threads hit the database at once, repeated runs
(`@RepeatedTest`), then invariant assertions: Σ debits = Σ credits, balances = Σ entries, no negatives.

**Why Testcontainers and not H2?**
The guarantees live in PostgreSQL features (deferred constraint triggers, row locks, `FOR NO KEY UPDATE`,
JSONB, role grants). H2 would test a different database.

**How do you know the tests actually test something?**
Mutation checks by hand: break the code (remove an ownership check, the reversal check, the sign rule
in reconciliation, the `saveAndFlush` in registration), confirm the tests go red, restore.

**Coverage?**
98% lines, 88% branches (unit + integration merged). CI fails below 95% / 85%. Coverage shows what ran,
not what was checked; the mutation checks and invariant assertions cover that.

---

## 9. Design and trade-offs

**Why a monolith?**
A transfer must atomically touch accounts, entries and the idempotency record. One database transaction
does that; microservices would need sagas. Packages by feature keep a split possible. ([ADR 0008](adr/0008-modular-monolith.md))

**What would you change for production?**
- Migrations as a separate job (the app container should not hold DDL credentials).
- Asymmetric JWT keys, refresh tokens, rate limiting, an external IdP.
- ShedLock for scheduled jobs on several instances.
- Write the audit log (table exists, not wired) and add correlation ids.
- Shard or batch `SYSTEM_CASH`; incremental reconciliation; load testing before any claims.
- Read replicas for statements and reconciliation.

**What was the hardest bug?**
Concurrent registrations of the same email returned 500: JPA's `save()` delays the INSERT until commit,
so the unique violation surfaced outside the code that translated it. `saveAndFlush` forces the INSERT
inside the try block; a 10-thread test proves it (and goes red without the fix).

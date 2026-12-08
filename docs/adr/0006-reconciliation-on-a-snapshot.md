# 0006. Reconciliation as SQL checks on a REPEATABLE READ snapshot

**Status:** Accepted

## Context
Defences can have holes. A bank needs to *detect* drift, not just hope it never happens: does every
cached balance equal the sum of its entries? Does the whole ledger balance? Running checks while
postings commit can produce false alarms (a balance read before, its entries read after a commit).

## Decision
- Six checks, one class each, each a single SQL aggregate run inside the database (no loading all
  rows into Java): transaction balanced, ≥ 2 entries, cached balance = Σ entries, global debits =
  credits, one transaction per idempotency key, `balance_after` chain.
- All checks of a run share one `REPEATABLE READ, READ ONLY` transaction: one consistent snapshot.
- The report (status, counts, JSONB discrepancies capped at 100 per check) is saved in its own
  transaction; a crashed check yields status ERROR, never a false PASSED.
- On demand (ADMIN) and nightly at 02:00 Asia/Kolkata via `@Scheduled`.

## Consequences
- Detects corruption from any source (bug, manual SQL, restore error) and keeps a history of results.
- Full scans: cost grows with the ledger. At scale, check incrementally (entries since the last
  verified checkpoint) or on a read replica.
- Multi-instance deployments would run the nightly job on every instance: needs ShedLock (out of scope).

## Alternatives rejected
- Checking in Java: slow and memory-hungry on big ledgers.
- No snapshot (READ COMMITTED): false positives under live traffic.
